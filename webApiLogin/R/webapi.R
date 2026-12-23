# Requests to the WebAPI Data Access plugin.

# Sends the API key only over https, or to this machine (tests, SSH tunnels).
openUrl <- function(url) {
  javaUrl <- tryCatch(rJava::.jnew("java/net/URL", url), error = function(e) {
    stopWith(sprintf("Not a valid WebAPI URL: %s", url), sprintf("URL WebAPI non valide : %s", url))
  })
  protocol <- tolower(rJava::.jcall(javaUrl, "S", "getProtocol"))
  host <- tolower(rJava::.jcall(javaUrl, "S", "getHost"))
  if (protocol != "https" && !(protocol == "http" && host %in% c("localhost", "127.0.0.1", "[::1]"))) {
    stopWith(
      sprintf("Refusing to send the WebAPI API key to %s: use an https:// URL.", url),
      sprintf("Refus d'envoyer la clé d'API WebAPI à %s : utilisez une URL https://.", url)
    )
  }
  rJava::.jcast(
    rJava::.jcall(javaUrl, "Ljava/net/URLConnection;", "openConnection"),
    "java/net/HttpURLConnection"
  )
}

# One request, through Java, which DatabaseConnector needs anyway.
sendRequest <- function(method, url, key) {
  rJava::.jinit()
  connection <- openUrl(url)
  on.exit(rJava::.jcall(connection, "V", "disconnect"))
  rJava::.jcall(connection, "V", "setRequestMethod", method)
  rJava::.jcall(connection, "V", "setInstanceFollowRedirects", FALSE)
  rJava::.jcall(connection, "V", "setConnectTimeout", 30000L)
  rJava::.jcall(connection, "V", "setReadTimeout", 120000L)
  rJava::.jcall(connection, "V", "setRequestProperty", "X-API-KEY", key)
  rJava::.jcall(connection, "V", "setRequestProperty", "Accept", "application/json")
  # The language of the plugin's own messages
  rJava::.jcall(connection, "V", "setRequestProperty", "User-Language", tr("en", "fr"))
  if (method == "POST") {
    rJava::.jcall(connection, "V", "setDoOutput", TRUE)
    rJava::.jcall(connection, "V", "setFixedLengthStreamingMode", 0L)
  }
  status <- tryCatch(rJava::.jcall(connection, "I", "getResponseCode"), error = function(e) {
    stopWith(
      sprintf("Cannot reach WebAPI at %s: %s", url, conditionMessage(e)),
      sprintf("WebAPI est injoignable à %s : %s", url, conditionMessage(e))
    )
  })
  stream <- rJava::.jcall(connection, "Ljava/io/InputStream;", if (status >= 400) "getErrorStream" else "getInputStream")
  body <- ""
  if (!rJava::is.jnull(stream)) {
    body <- rawToChar(as.raw(rJava::.jcall(stream, "[B", "readAllBytes")))
    Encoding(body) <- "UTF-8"
  }
  list(status = status, body = body)
}

# The parsed answer, or an error saying what to do about it
callWebApi <- function(method, settings, path) {
  response <- sendRequest(method, paste0(settings$url, "/data-access/", path), settings$key)
  # parse_json, unlike fromJSON, never reads a file or URL
  content <- tryCatch(jsonlite::parse_json(response$body, simplifyVector = TRUE), error = function(e) NULL)
  if (response$status == 200 && is.list(content)) {
    return(content)
  }
  message <- if (is.list(content)) content$message
  detail <- if (is.null(message)) "" else paste0(" ", message)
  switch(as.character(response$status),
    "401" = stopWith(
      paste0("WebAPI did not accept the API key (401).", detail),
      paste0("WebAPI a refusé la clé d'API (401).", detail)
    ),
    "403" = stopWith(
      paste0("WebAPI refused access (403): your account needs the DB_MAINTENANCE permission, and READ access to the source.", detail),
      paste0("WebAPI a refusé l'accès (403) : votre compte doit avoir la permission DB_MAINTENANCE et l'accès READ à la source.", detail)
    ),
    "404" = stopWith(
      paste0("Not found in WebAPI (404): the source key is wrong, the WebAPI Data Access plugin is not installed, or its database logins are turned off.", detail),
      paste0("Introuvable dans WebAPI (404) : la clé de la source est erronée, le plugin WebAPI Data Access n'est pas installé, ou ses connexions à la base sont désactivées.", detail)
    ),
    stopWith(
      sprintf("Unexpected answer from WebAPI (%d).%s", response$status, detail),
      sprintf("Réponse inattendue de WebAPI (%d).%s", response$status, detail)
    )
  )
}

#' List the WebAPI sources your API key can use
#'
#' @inheritParams webApiConnectionDetails
#'
#' @return
#' A data frame with one row per source, and columns `sourceKey`, `sourceName`,
#' `cdmSchema`, `vocabSchema` and `resultsSchema` (`NA` if WebAPI has none).
#'
#' @examples
#' \dontrun{
#' sources <- listWebApiSources()
#' }
#' @export
listWebApiSources <- function(webApiUrl = NULL, webApiKey = NULL) {
  sources <- callWebApi("GET", webApiSettings(webApiUrl, webApiKey), "sources")
  columns <- c("sourceKey", "sourceName", "cdmSchema", "vocabSchema", "resultsSchema")
  values <- lapply(columns, function(name) {
    if (is.null(sources[[name]])) rep(NA_character_, NROW(sources)) else as.character(sources[[name]])
  })
  as.data.frame(stats::setNames(values, columns))
}
