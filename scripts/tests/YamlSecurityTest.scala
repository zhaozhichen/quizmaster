import app.models.quiz.config.ValidatingYamlParser
import app.models.quiz.config.ValidatingYamlParser.ParsableValue.StringValue
import scala.util.Try

object YamlSecurityTest {
  def main(args: Array[String]): Unit = {
    assert(ValidatingYamlParser.parse("ordinary quiz text", StringValue) == "ordinary quiz text")
    assert(Try(ValidatingYamlParser.parse("!!java.lang.String ordinary", StringValue)).isFailure)
    println("YAML tests passed: plain value accepted; Java object tags rejected")
  }
}
