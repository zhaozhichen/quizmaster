package hydro.models.access

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.{Files, Path, StandardCopyOption, StandardOpenOption}
import java.util.Base64
import app.api.Picklers._
import boopickle.Default._
import hydro.models.modification.EntityModification
import play.api.libs.json.Json
import scala.collection.immutable.Seq

// This directory is private server storage; it is never served as a quiz asset.
final class EntitySnapshotStore(path: Path) {
  def load(): Seq[EntityModification] = {
    Files.createDirectories(path.toAbsolutePath.getParent)
    if (!Files.exists(path)) Seq()
    else {
      val json = Json.parse(Files.readAllBytes(path))
      require((json \ "version").as[Int] == 1, "Unsupported quiz snapshot format")
      val data = Base64.getDecoder.decode((json \ "snapshot").as[String])
      Unpickle[Seq[EntityModification]].fromBytes(ByteBuffer.wrap(data))
    }
  }

  def save(entities: Seq[EntityModification]): Unit = {
    val buffer = Pickle.intoBytes(entities)
    val bytes = new Array[Byte](buffer.remaining())
    buffer.get(bytes)
    val content = Json.stringify(Json.obj("version" -> 1, "snapshot" -> Base64.getEncoder.encodeToString(bytes))).getBytes("UTF-8")
    val parent = path.toAbsolutePath.getParent
    Files.createDirectories(parent)
    val temp = Files.createTempFile(parent, "quiz-state-", ".tmp")
    try {
      val channel = FileChannel.open(temp, StandardOpenOption.WRITE)
      try {
        val output = ByteBuffer.wrap(content)
        while (output.hasRemaining) channel.write(output)
        channel.force(true)
      }
      finally channel.close()
      Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      val directory = FileChannel.open(parent, StandardOpenOption.READ)
      try directory.force(true) finally directory.close()
    } finally Files.deleteIfExists(temp)
  }
}
