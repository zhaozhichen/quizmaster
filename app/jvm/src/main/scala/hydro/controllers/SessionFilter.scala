package hydro.controllers

import javax.inject.Inject
import akka.stream.Materializer
import play.api.mvc._
import scala.concurrent.{ExecutionContext, Future, blocking}

class SessionFilter @Inject() (implicit val mat: Materializer, ec: ExecutionContext, configuration: play.api.Configuration) extends Filter {
  require(!configuration.get[Boolean]("play.server.akka.http2.enabled") &&
    !configuration.get[Boolean]("akka.http.server.preview.enable-http2"),
    "HTTP/2 must remain disabled until the Akka HTTP implementation is upgraded")
  private val readRpc = Set("getInitialData", "getAllEntities", "executeDataQuery", "executeCountQuery")
  def apply(next: RequestHeader => Future[Result])(request: RequestHeader): Future[Result] = {
    if (request.path.startsWith("/import/")) return Future.successful(Results.Forbidden("Remote import is disabled"))
    if (request.path == "/externalapi/healthcheck/" && (request.method == "GET" || request.method == "HEAD")) return next(request)
    val rpc = request.path.stripPrefix("/scalajsapi/")
    val admin = request.path.startsWith("/import/") || request.path.startsWith("/rounds/") ||
      (request.path.startsWith("/scalajsapi/") && !readRpc.contains(rpc))
    Future(blocking(SessionAuthorization.allowed(request, admin))).flatMap { allowed =>
      if (allowed) next(request) else Future.successful(Results.Unauthorized("Authentication required"))
    }
  }
}
