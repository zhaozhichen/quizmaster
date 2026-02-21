package app.models.quiz.config

import java.io.File
import java.nio.file.{Files, Paths}
import scala.collection.mutable
import scala.io.Source
import com.google.inject.{AbstractModule, Provides, Singleton}
import play.api.{Configuration, Logger}
import hydro.common.ResourceFiles
import com.google.common.base.Throwables
import app.common.QuizAssets

final class QuizConfigManagerModule extends AbstractModule {
  override def configure() = {}
  
  @Provides()
  @Singleton()
  def quizConfigManager(
      playConfiguration: play.api.Configuration,
      quizAssets: QuizAssets,
      quizConfigParsableValue: QuizConfigParsableValue,
  ): QuizConfigManager = {
    new QuizConfigManager(playConfiguration, quizAssets, quizConfigParsableValue)
  }
}

class QuizConfigManager(
    playConfiguration: Configuration,
    quizAssets: QuizAssets,
    quizConfigParsableValue: QuizConfigParsableValue,
) {
  private val logger: Logger = Logger(this.getClass())
  private val configsCache: mutable.Map[String, QuizConfig] = mutable.Map()
  private val defaultConfigPath = playConfiguration.get[String]("app.quiz.configYamlFilePath")
  
  /**
   * 扫描 conf/quiz/ 目录下的所有 .yml 文件
   */
  def listAvailableQuizzes(): scala.collection.immutable.Seq[String] = {
    val quizDir = ResourceFiles.canonicalizePath("conf/quiz")
    val dir = new File(quizDir)
    
    if (dir.exists() && dir.isDirectory) {
      dir.listFiles()
        .filter(_.getName.endsWith(".yml"))
        .map(_.getName.replace(".yml", ""))
        .sorted
        .toVector
    } else {
      scala.collection.immutable.Seq.empty
    }
  }
  
  /**
   * 获取指定名称的quiz配置
   */
  def getQuizConfig(quizName: String): Option[QuizConfig] = {
    // 如果缓存中有，直接返回
    if (configsCache.contains(quizName)) {
      return Some(configsCache(quizName))
    }
    
    // 否则加载配置
    val configPath = if (quizName.isEmpty || quizName == "default") {
      defaultConfigPath
    } else {
      s"conf/quiz/$quizName.yml"
    }
    
    try {
      val canonicalPath = ResourceFiles.canonicalizePath(configPath)
      
      if (!Files.exists(Paths.get(canonicalPath))) {
        logger.warn(s"Quiz config file not found: $canonicalPath")
        return None
      }
      
      val stringData = Source.fromFile(canonicalPath).mkString
      val config = ValidatingYamlParser.parse(stringData, quizConfigParsableValue)
      
      // 缓存配置
      configsCache(quizName) = config
      Some(config)
    } catch {
      case e: Throwable =>
        val stackTrace = Throwables.getStackTraceAsString(e)
        logger.error(s"Error when parsing quiz config $configPath:\n\n$stackTrace")
        None
    }
  }
  
  /**
   * 获取默认quiz配置
   */
  def getDefaultQuizConfig(): QuizConfig = {
    getQuizConfig("default").getOrElse {
      throw new RuntimeException(s"Default quiz config not found at $defaultConfigPath")
    }
  }
  
  /**
   * 清除缓存（用于重新加载配置）
   */
  def clearCache(quizName: String): Unit = {
    configsCache.remove(quizName)
  }
  
  /**
   * 清除所有缓存
   */
  def clearAllCache(): Unit = {
    configsCache.clear()
  }
}

