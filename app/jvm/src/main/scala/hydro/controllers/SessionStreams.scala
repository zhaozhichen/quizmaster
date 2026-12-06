package hydro.controllers

import akka.NotUsed
import akka.actor.Cancellable
import akka.stream.scaladsl.{Flow, Source}
import scala.concurrent.{ExecutionContext, Future, blocking}
import scala.concurrent.duration._

object SessionStreams {
  def everyMessage[T](authorized: () => Boolean)(implicit ec: ExecutionContext): Flow[T, T, NotUsed] =
    Flow[T].mapAsync(1) { message =>
      Future(blocking {
        if (!authorized()) throw new SecurityException("Session no longer authorized")
        message
      })
    }

  def expiryMonitor(authorized: () => Boolean, interval: FiniteDuration = 30.seconds)
      (implicit ec: ExecutionContext): Source[Array[Byte], Cancellable] =
    Source.tick(interval, interval, ())
      .mapAsync(1)(_ => Future(blocking(authorized())))
      .filter(allowed => !allowed)
      .map[Array[Byte]](_ => throw new SecurityException("Session no longer authorized"))
}
