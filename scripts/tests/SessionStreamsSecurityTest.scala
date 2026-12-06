import java.util.concurrent.atomic.AtomicBoolean
import akka.actor.ActorSystem
import akka.stream.{ActorMaterializer, OverflowStrategy}
import akka.stream.scaladsl.{Keep, Sink, Source}
import hydro.controllers.{SessionStreams, SessionFilter}
import scala.concurrent.Await
import scala.concurrent.duration._
import scala.util.Try

object SessionStreamsSecurityTest {
  def main(args: Array[String]): Unit = {
    implicit val system = ActorSystem("session-security-test")
    implicit val materializer = ActorMaterializer()
    implicit val ec = system.dispatcher
    val active = new AtomicBoolean(true)
    try {
      def config(http2: Boolean) = play.api.Configuration(
        "play.server.akka.http2.enabled" -> http2,
        "akka.http.server.preview.enable-http2" -> false)
      assert(Try(new SessionFilter()(materializer, ec, config(false))).isSuccess)
      assert(Try(new SessionFilter()(materializer, ec, config(true))).isFailure,
        "unpatched HTTP/2 was allowed to start")
      val (input, output) = Source.queue[Int](1, OverflowStrategy.backpressure)
        .via(SessionStreams.everyMessage[Int](() => active.get()))
        .toMat(Sink.queue[Int]())(Keep.both).run()
      Await.result(input.offer(1), 2.seconds)
      assert(Await.result(output.pull(), 2.seconds).contains(1))
      active.set(false)
      Await.result(input.offer(2), 2.seconds)
      assert(Try(Await.result(output.pull(), 2.seconds)).isFailure, "revoked RPC message was processed")

      active.set(true)
      val push = Source.single(Array[Byte](1)).concat(Source.maybe[Array[Byte]])
        .merge(SessionStreams.expiryMonitor(() => active.get(), 50.millis))
        .runWith(Sink.queue[Array[Byte]]())
      assert(Await.result(push.pull(), 2.seconds).isDefined)
      active.set(false)
      assert(Try(Await.result(push.pull(), 2.seconds)).isFailure, "revoked push connection stayed open")
      println("Session stream security tests passed: authorized RPC, per-message revocation, idle push revocation")
    } finally Await.result(system.terminate(), 5.seconds)
  }
}
