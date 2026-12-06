package hydro.controllers

import java.net.{HttpURLConnection, URL}
import play.api.mvc.RequestHeader

object SessionAuthorization {
  def allowed(request: RequestHeader, admin: Boolean = false): Boolean = {
    if (request.headers.get("Origin").exists(_ != "https://quizmaster.ktizo.io")) return false
    val cookie = request.headers.get("Cookie").getOrElse("")
    if (cookie.isEmpty) return false
    var connection: HttpURLConnection = null
    try {
      connection = new URL("http://auth:3000/auth/verify").openConnection().asInstanceOf[HttpURLConnection]
      connection.setInstanceFollowRedirects(false)
      connection.setConnectTimeout(3000)
      connection.setReadTimeout(3000)
      connection.setRequestProperty("Cookie", cookie)
      connection.setRequestProperty("X-Forwarded-Host", "quizmaster.ktizo.io")
      connection.setRequestProperty("X-Forwarded-Proto", "https")
      connection.setRequestProperty("X-Forwarded-Uri", request.path)
      connection.setRequestProperty("X-Forwarded-Method", request.method)
      if (admin) connection.setRequestProperty("X-Ktizo-Require-Admin", "true")
      connection.getResponseCode == 200 &&
        connection.getHeaderField("X-Auth-Status") == "authenticated" &&
        (!admin || connection.getHeaderField("X-User-Admin") == "true")
    } catch { case _: Exception => false }
    finally { if (connection != null) connection.disconnect() }
  }
}
