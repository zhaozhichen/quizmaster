package app.common

import java.io.BufferedReader
import java.io.DataInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import com.google.common.base.CharMatcher
import com.google.common.hash
import com.google.common.hash.Hashing
import com.google.common.io.BaseEncoding
import com.google.common.io.ByteStreams
import com.google.inject._
import hydro.common.CollectionUtils.conditionalOption
import hydro.common.GuavaReplacement.Iterables.getOnlyElement
import hydro.common.GuavaReplacement.Splitter
import hydro.common.ResourceFiles

import scala.collection.immutable.Seq
import scala.util.Failure
import scala.util.Success
import scala.util.Try

@Singleton
final class QuizAssets @Inject() (implicit
    playConfiguration: play.api.Configuration
) {

  lazy val configPath: Path = {
    val configLocation = playConfiguration.get[String]("app.quiz.configYamlFilePath")
    Paths.get(ResourceFiles.canonicalizePath(configLocation)).getParent
  }

  def toFullPath(source: String): Path = {
    fullPathOrValidationError(source).get
  }

  def assetExistsOrValidationError(source: String): Option[String] = {
    fullPathOrValidationError(source) match {
      case Success(_)         => None
      case Failure(exception) => Some(exception.getMessage)
    }
  }

  /**
   * If the given source is local, inserts extensions until a local file exists that matches the path.
   */
  def toLenientlyMatchedLocalPath(path: String, extensions: Seq[String]): String = {
    if (isLocalFile(path)) {
      val matchedPaths = for {
        pathToTry <- path +: extensions.map(path + "." + _)
        assetFolder <- Seq("assets", "images", "audio", "video")
        fullPath <- Some(configPath.resolve(assetFolder).resolve(pathToTry))
        if Files.exists(fullPath)
      } yield pathToTry

      matchedPaths.headOption getOrElse path
    } else {
      path // Do nothing
    }
  }

  private def isLocalFile(source: String): Boolean = {
    !source.toLowerCase.startsWith("http://") && !source.toLowerCase.startsWith("https://")
  }

  private def fullPathOrValidationError(source: String): Try[Path] = {
    if (isLocalFile(source)) {
      fullPathOrValidationErrorFromRelativePath(source)
    } else {
      fullPathOrValidationErrorFromUrl(source)
    }
  }

  private def fullPathOrValidationErrorFromRelativePath(relativePath: String): Try[Path] = Try {
    val relative = Paths.get(relativePath)
    require(!relative.isAbsolute && !relative.normalize.startsWith(".."), "Invalid asset path")
    val configRoot = configPath.toRealPath()
    val existingPaths = for {
      assetFolder <- Seq("assets", "images", "audio", "video")
      root <- Try(configRoot.resolve(assetFolder).toRealPath()).toOption
      if root.startsWith(configRoot)
      candidate <- Try(root.resolve(relative).toRealPath()).toOption
      if candidate.startsWith(root) && Files.isRegularFile(candidate)
    } yield candidate
    require(existingPaths.size == 1, "Asset not found")
    existingPaths.head
  }

  private def fullPathOrValidationErrorFromUrl(url: String): Try[Path] = {
    val hashed = Hashing.sha256().hashString(url, StandardCharsets.UTF_8).toString
    val extension = Splitter.on('.').omitEmptyStrings().trimResults().split(url).lastOption getOrElse ""
    val filename =
      if (extension.length <= 4 && CharMatcher.javaLetterOrDigit().matchesAllOf(extension))
        s"$hashed.$extension"
      else hashed
    val filePath = configPath.resolve("assets_cache").resolve(filename)

    Try {
      val root = configPath.toRealPath()
      val cache = root.resolve("assets_cache").toRealPath()
      val file = filePath.toRealPath()
      require(cache.startsWith(root) && file.startsWith(cache) && Files.isRegularFile(file), "Asset not cached")
      file
    }
  }
}
