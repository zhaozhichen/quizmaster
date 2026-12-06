import java.nio.file.Files
import app.common.FixedPointNumber
import app.models.quiz.Team
import hydro.models.access.EntitySnapshotStore
import hydro.models.modification.EntityModification
import scala.collection.immutable.Seq
import scala.util.Try

object EntitySnapshotSecurityTest {
  def main(args: Array[String]): Unit = {
    val directory = Files.createTempDirectory("quiz-snapshot-test")
    val file = directory.resolve("state.json")
    try {
      val first = new EntitySnapshotStore(file)
      assert(first.load().isEmpty)
      val entities: Seq[EntityModification] = Seq(EntityModification.createAddWithRandomId(Team(name = "fixture", score = FixedPointNumber(5), index = 0)))
      first.save(entities)
      val restarted = new EntitySnapshotStore(file)
      assert(restarted.load() == entities, "entities did not survive restart")
      restarted.save(Seq())
      assert(new EntitySnapshotStore(file).load().isEmpty, "deleted entities came back")
      Files.write(file, "corrupt".getBytes("UTF-8"))
      assert(Try(new EntitySnapshotStore(file).load()).isFailure, "corruption silently discarded data")
      println("Snapshot tests passed: new store, persisted entity, restart, deletion, corruption fails closed")
    } finally { Files.deleteIfExists(file); Files.deleteIfExists(directory) }
  }
}
