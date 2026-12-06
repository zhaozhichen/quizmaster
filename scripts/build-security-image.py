#!/usr/bin/env python3
"""Build reviewed security classes and pinned dependencies over the deployed ABI.

The historical source tree and shipped gameplay ABI differ. The immutable base
supplies that gameplay distribution; security-dependencies.json pins replacement
Maven artifacts, removals, compiler and JRE. Jar filenames remain unchanged to
match the distribution launcher; inspect Maven metadata or the manifest for
actual versions. Example original base:
sha256:1ba7c80f6eab27790dc9351d60d2acf6aab463a40a25c07568fb3fed7bd773dc
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ["hydro/controllers/SessionAuthorization.scala", "hydro/controllers/SessionFilter.scala",
           "hydro/controllers/InternalApi.scala", "app/controllers/helpers/ScalaJsApiCallerImpl.scala",
           "app/common/QuizAssets.scala", "app/controllers/Application.scala", "hydro/controllers/SessionStreams.scala",
           "hydro/models/access/EntitySnapshotStore.scala", "hydro/models/access/JvmEntityAccessBase.scala",
           "app/models/quiz/config/ValidatingYamlParser.scala",
           "play/api/libs/logback/LogbackLoggerConfigurator.scala"]
TESTS = ["QuizAssetsSecurityTest", "SessionStreamsSecurityTest", "EntitySnapshotSecurityTest", "YamlSecurityTest"]


def run(*args):
    subprocess.run(args, check=True)


def download(spec):
    content = urllib.request.urlopen(spec["url"], timeout=30).read()
    if hashlib.sha256(content).hexdigest() != spec["sha256"]:
        raise RuntimeError("Dependency integrity check failed: " + spec["url"])
    return content


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-image", required=True, help="Immutable original image ID or repository digest")
    parser.add_argument("--tag", required=True)
    args = parser.parse_args()
    if not (args.base_image.startswith("sha256:") or "@sha256:" in args.base_image):
        parser.error("A pinned image digest is required")
    manifest = json.loads((ROOT / "scripts/security-dependencies.json").read_text())
    runtime = manifest["runtime_image"]
    if "@sha256:" not in runtime:
        parser.error("A pinned JRE runtime digest is required")
    with tempfile.TemporaryDirectory(prefix="quizmaster-security-") as temp:
        temp = Path(temp)
        cid = subprocess.check_output(["docker", "create", args.base_image], text=True).strip()
        try:
            run("docker", "cp", f"{cid}:/app/lib", str(temp / "lib"))
        finally:
            run("docker", "rm", cid)
        for filename in manifest["remove"]:
            (temp / "lib" / filename).unlink()
        for filename, spec in manifest["replacements"].items():
            (temp / "lib" / filename).write_bytes(download(spec))
        (temp / "compiler.jar").write_bytes(download(manifest["compiler"]))
        classes = temp / "classes"
        classes.mkdir()
        cp = ":".join(str(p) for p in (temp / "lib").glob("*.jar"))
        run("java", "-Dscala.usejavacp=true", "-cp", str(temp / "compiler.jar") + ":" + cp,
            "scala.tools.nsc.Main", "-classpath", cp, "-d", str(classes),
            *(str(ROOT / "app/jvm/src/main/scala" / source) for source in SOURCES),
            *(str(ROOT / "scripts/tests" / (test + ".scala")) for test in TESTS))
        for test in TESTS:
            run("docker", "run", "--rm", "--network", "none", "-v", str(temp) + ":/security-build:ro",
                "--workdir", "/security-build", "--entrypoint", "java", runtime,
                "-cp", "classes:lib/*", test)
        original = temp / "lib/server.server-1.0-sans-externalized.jar"
        patched = temp / "server.server-1.0-sans-externalized.jar"
        replacements = {str(p.relative_to(classes)): p.read_bytes() for p in classes.rglob("*.class")
                        if not p.name.startswith(tuple(TESTS)) and not str(p.relative_to(classes)).startswith("play/api/libs/logback/")}
        with zipfile.ZipFile(original) as src, zipfile.ZipFile(patched, "w", compression=zipfile.ZIP_DEFLATED) as dst:
            for item in src.infolist():
                if item.filename not in replacements:
                    dst.writestr(item, src.read(item.filename))
            for name, content in replacements.items():
                dst.writestr(name, content)
        logback_adapter = temp / "lib/com.typesafe.play.play-logback_2.12-2.8.20.jar"
        adapter_patch = temp / "logback-adapter.jar"
        adapter_classes = {str(p.relative_to(classes)): p.read_bytes()
                           for p in (classes / "play/api/libs/logback").glob("*.class")}
        with zipfile.ZipFile(logback_adapter) as src, zipfile.ZipFile(adapter_patch, "w", compression=zipfile.ZIP_DEFLATED) as dst:
            for item in src.infolist():
                if item.filename not in adapter_classes:
                    dst.writestr(item, src.read(item.filename))
            for name, content in adapter_classes.items():
                dst.writestr(name, content)
        shutil.copyfile(adapter_patch, logback_adapter)
        base_id = subprocess.check_output(["docker", "image", "inspect", args.base_image, "--format", "{{.Id}}"], text=True).strip()
        local_base = "quizmaster-security-base:" + base_id.split(":")[-1]
        run("docker", "tag", args.base_image, local_base)
        shutil.copyfile(ROOT / "conf/application.conf", temp / "application.conf")
        shutil.copyfile(ROOT / "scripts/security-dependencies.json", temp / "security-dependencies.json")
        removed = " ".join("/app/lib/" + name for name in manifest["remove"])
        (temp / "Dockerfile").write_text(
            f"FROM {local_base} AS distribution\nFROM {runtime}\nWORKDIR /app\n"
            f'LABEL org.ktizo.security-base="{base_id}"\n'
            "COPY --from=distribution /app /app\nCOPY lib /app/lib\n"
            f"RUN rm -f {removed} /app/RUNNING_PID\n"
            "COPY server.server-1.0-sans-externalized.jar /app/lib/server.server-1.0-sans-externalized.jar\n"
            "COPY application.conf /app/conf/application.conf\n"
            "COPY security-dependencies.json /app/security-dependencies.json\n"
            'EXPOSE 9000\nCMD ["bin/server"]\n')
        run("docker", "build", "-t", args.tag, str(temp))


if __name__ == "__main__":
    main()
