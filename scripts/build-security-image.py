#!/usr/bin/env python3
"""Compile the security boundary against a pinned deployed Quizmaster ABI.

The historical source tree and shipped game model ABI differ. This build keeps
that known-working gameplay distribution and replaces only the reviewed boundary
classes. A full source/ABI reconciliation remains separate maintenance work.
Example base deployed before this patch:
sha256:1ba7c80f6eab27790dc9351d60d2acf6aab463a40a25c07568fb3fed7bd773dc
"""
import argparse
import hashlib
from pathlib import Path
import subprocess
import shutil
import tempfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ["hydro/controllers/SessionAuthorization.scala", "hydro/controllers/SessionFilter.scala",
           "hydro/controllers/InternalApi.scala", "app/controllers/helpers/ScalaJsApiCallerImpl.scala",
           "app/common/QuizAssets.scala", "app/controllers/Application.scala", "hydro/controllers/SessionStreams.scala",
           "hydro/models/access/EntitySnapshotStore.scala", "hydro/models/access/JvmEntityAccessBase.scala"]
COMPILER_SHA = "b3d41a2887c114821878d45c1cb43cf7576c6854c7a303ef3d7be866dc44de34"


def run(*args):
    subprocess.run(args, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-image", required=True, help="Immutable local image ID or repository digest")
    parser.add_argument("--tag", required=True)
    args = parser.parse_args()
    if not (args.base_image.startswith("sha256:") or "@sha256:" in args.base_image):
        parser.error("A pinned image digest is required")
    with tempfile.TemporaryDirectory(prefix="quizmaster-security-") as temp:
        temp = Path(temp)
        cid = subprocess.check_output(["docker", "create", args.base_image], text=True).strip()
        try:
            run("docker", "cp", f"{cid}:/app/lib", str(temp / "lib"))
        finally:
            run("docker", "rm", cid)
        compiler = urllib.request.urlopen("https://repo.maven.apache.org/maven2/org/scala-lang/scala-compiler/2.12.2/scala-compiler-2.12.2.jar", timeout=30).read()
        if hashlib.sha256(compiler).hexdigest() != COMPILER_SHA:
            raise RuntimeError("Scala compiler integrity check failed")
        (temp / "compiler.jar").write_bytes(compiler)
        classes = temp / "classes"
        classes.mkdir()
        cp = ":".join(str(p) for p in (temp / "lib").glob("*.jar"))
        run("java", "-Dscala.usejavacp=true", "-cp", str(temp / "compiler.jar") + ":" + cp,
            "scala.tools.nsc.Main", "-classpath", cp, "-d", str(classes),
            *(str(ROOT / "app/jvm/src/main/scala" / source) for source in SOURCES),
            str(ROOT / "scripts/tests/QuizAssetsSecurityTest.scala"),
            str(ROOT / "scripts/tests/SessionStreamsSecurityTest.scala"),
            str(ROOT / "scripts/tests/EntitySnapshotSecurityTest.scala"))
        run("java", "-cp", str(classes) + ":" + cp, "QuizAssetsSecurityTest")
        run("java", "-cp", str(classes) + ":" + cp, "SessionStreamsSecurityTest")
        run("java", "-cp", str(classes) + ":" + cp, "EntitySnapshotSecurityTest")
        original = temp / "lib/server.server-1.0-sans-externalized.jar"
        patched = temp / "server.server-1.0-sans-externalized.jar"
        replacements = {str(p.relative_to(classes)): p.read_bytes() for p in classes.rglob("*.class") if not p.name.startswith(("QuizAssetsSecurityTest", "SessionStreamsSecurityTest", "EntitySnapshotSecurityTest"))}
        with zipfile.ZipFile(original) as src, zipfile.ZipFile(patched, "w", compression=zipfile.ZIP_DEFLATED) as dst:
            for item in src.infolist():
                if item.filename not in replacements:
                    dst.writestr(item, src.read(item.filename))
            for name, content in replacements.items():
                dst.writestr(name, content)
        base_id = subprocess.check_output(["docker", "image", "inspect", args.base_image, "--format", "{{.Id}}"], text=True).strip()
        local_base = "quizmaster-security-base:" + base_id.split(":")[-1]
        run("docker", "tag", args.base_image, local_base)
        shutil.copyfile(ROOT / "conf/application.conf", temp / "application.conf")
        (temp / "Dockerfile").write_text(f"FROM {local_base}\nLABEL org.ktizo.security-base=\"{base_id}\"\nCOPY server.server-1.0-sans-externalized.jar /app/lib/server.server-1.0-sans-externalized.jar\nCOPY application.conf /app/conf/application.conf\n")
        run("docker", "build", "-t", args.tag, str(temp))


if __name__ == "__main__":
    main()
