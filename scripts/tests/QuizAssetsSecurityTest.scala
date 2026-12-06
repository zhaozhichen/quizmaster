import java.nio.file.{Files, Path}
import app.common.QuizAssets
import play.api.Configuration

object QuizAssetsSecurityTest {
  def main(args: Array[String]): Unit = {
    val root = Files.createTempDirectory("quiz-assets-test")
    val configFile = Files.write(root.resolve("quiz.yml"), Array.emptyByteArray)
    val assets = Files.createDirectory(root.resolve("assets"))
    val outside = Files.createTempDirectory("quiz-outside-test")
    val fixture = Files.write(assets.resolve("sample.txt"), "fixture".getBytes("UTF-8"))
    val other = Files.write(outside.resolve("private.txt"), "private".getBytes("UTF-8"))
    Files.createSymbolicLink(assets.resolve("escape"), outside)
    implicit val config = Configuration("app.quiz.configYamlFilePath" -> root.resolve("quiz.yml").toString)
    val resolver = new QuizAssets
    try {
      assert(resolver.toFullPath("sample.txt") == fixture.toRealPath())
      for (path <- Seq("../quiz.yml", other.toString, "escape/private.txt", "http://127.0.0.1:9/private", "https://example.invalid/private")) {
        assert(resolver.assetExistsOrValidationError(path).isDefined, "unsafe asset accepted")
      }
      println("QuizAssets security tests passed: normal asset, traversal, absolute path, symlink, remote fetch")
    } finally {
      Files.deleteIfExists(assets.resolve("escape"))
      Files.deleteIfExists(fixture)
      Files.deleteIfExists(assets)
      Files.deleteIfExists(configFile)
      Files.deleteIfExists(root)
      Files.deleteIfExists(other)
      Files.deleteIfExists(outside)
    }
  }
}
