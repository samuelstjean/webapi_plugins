# API keys and logins by id. In memory only: they must not be reachable from the
# connection details, which users may save to a file.
memory <- local({
  settings <- list()
  logins <- list()
  list(
    getSettings = function(id) settings[[id]],
    setSettings = function(id, value) settings[[id]] <<- value,
    getLogin = function(id) logins[[id]],
    setLogin = function(id, value) logins[[id]] <<- value,
    clearLogins = function() logins <<- list()
  )
})

#' Forget the database logins kept in memory
#'
#' Logins are reused until shortly before they expire. Use this if the database
#' refuses one earlier, for example because it was revoked: the next connection
#' then gets a new login.
#'
#' @export
clearWebApiLogins <- function() {
  memory$clearLogins()
  invisible(NULL)
}

# A login for this source: from memory, or a new one if there is none or it is
# about to expire
getLogin <- function(id, settings, sourceKey) {
  login <- memory$getLogin(id)
  if (!is.null(login) && Sys.time() < login$renewAt) {
    return(login)
  }
  login <- callWebApi("POST", settings, paste0(utils::URLencode(sourceKey, reserved = TRUE), "/db-credentials"))
  now <- Sys.time()
  login$expiresAt <- parseUtcTime(login$expiresAt)
  if (is.null(login$user) || is.null(login$password) || is.na(login$expiresAt)) {
    stopWith(
      "WebAPI's answer has no database user, password and expiry time in UTC.",
      "La réponse de WebAPI ne contient pas d'utilisateur, de mot de passe et d'heure d'expiration en UTC."
    )
  }
  if (login$expiresAt <= now) {
    stopWith(
      sprintf("The new database login expired at %s UTC, but this computer's clock says %s UTC: check the clocks.", format(login$expiresAt), format(now, tz = "UTC")),
      sprintf("La nouvelle connexion a expiré à %s UTC, mais l'horloge de cet ordinateur indique %s UTC : vérifiez les horloges.", format(login$expiresAt), format(now, tz = "UTC"))
    )
  }
  # 5 minutes early, or at half its life if it is a short one
  login$renewAt <- login$expiresAt - min(300, as.numeric(login$expiresAt - now, units = "secs") / 2)
  message(tr(
    sprintf("Database login %s from WebAPI for source %s, valid until %s UTC", login$user, sourceKey, format(login$expiresAt)),
    sprintf("Connexion %s fournie par WebAPI pour la source %s, valide jusqu'à %s UTC", login$user, sourceKey, format(login$expiresAt))
  ))
  memory$setLogin(id, login)
  login
}

# The login for a new connection. DatabaseConnector hides errors in the user and
# password behind a message about threads, so they are also shown here.
loginForConnection <- function(id, webApiUrl, sourceKey) {
  withCallingHandlers(
    {
      settings <- memory$getSettings(id)
      if (is.null(settings)) {
        # Another R session than the one that made the connection details
        settings <- webApiSettings(webApiUrl, NULL)
      }
      getLogin(id, settings, sourceKey)
    },
    error = function(e) message(conditionMessage(e))
  )
}

# DatabaseConnector asks for the user first. The password is then of that same
# login, even if it became due for renewal in between.
passwordForConnection <- function(id, webApiUrl, sourceKey) {
  login <- memory$getLogin(id)
  if (is.null(login) || Sys.time() >= login$expiresAt) {
    login <- loginForConnection(id, webApiUrl, sourceKey)
  }
  login$password
}

# NA unless this is a time in UTC, such as 2026-01-31T12:00:00Z
parseUtcTime <- function(value) {
  if (!is.character(value) || !grepl("Z$", value)) {
    return(NA)
  }
  as.POSIXct(value, format = "%Y-%m-%dT%H:%M:%OS", tz = "UTC")
}

#' Connection details that log in with a WebAPI API key
#'
#' @description
#' Creates connection details as [DatabaseConnector::createConnectionDetails()]
#' does, for [DatabaseConnector::connect()] and all packages that use it. Instead
#' of a fixed user and password, every new connection uses a short-lived database
#' login that WebAPI issues for your API key. The login is renewed when needed,
#' so the connection details can be used for jobs that take longer than a login
#' is valid. The API key and login are only kept in memory: they are not in the
#' connection details, also not if you save those to a file.
#'
#' WebAPI needs the WebAPI Data Access plugin, and your account the
#' `DB_MAINTENANCE` permission and READ access to the source. The plugin
#' currently only issues logins for PostgreSQL.
#'
#' @param sourceKey        The key of the source in WebAPI, see [listWebApiSources()].
#' @param dbms             The database platform, as in
#'                         [DatabaseConnector::createConnectionDetails()]. BigQuery,
#'                         Snowflake and Spark need a connection string.
#' @param host,port,database Where the database is, if this computer reaches it
#'                         differently than WebAPI says. By default as WebAPI says.
#' @param connectionString A JDBC connection string, without user and password, to use
#'                         instead of `host`, `port`, `database` and `extraSettings`. For
#'                         PostgreSQL, WebAPI's SSL mode is added unless it has an `sslmode`.
#' @param extraSettings    Additional connection settings, as in
#'                         [DatabaseConnector::createConnectionDetails()]. For PostgreSQL,
#'                         WebAPI's SSL mode is used unless `sslmode` is given here.
#' @param pathToDriver     The folder with the JDBC driver.
#' @param webApiUrl        The URL of WebAPI, such as `"https://server.org/WebAPI"`. By default
#'                         the environment variable `WEBAPI_URL`, or else `base_url` in the
#'                         config file `~/.config/webapi_data_access.toml` (or the file named by
#'                         `WEBAPI_DATA_ACCESS_CONFIG`).
#' @param webApiKey        Your WebAPI API key. Do not write it in a script: by default it is the
#'                         environment variable `WEBAPI_API_KEY`, or else `api_key` in the config
#'                         file.
#'
#' @return
#' An object of class `ConnectionDetails`.
#'
#' @examples
#' \dontrun{
#' connectionDetails <- webApiConnectionDetails("SYNTHEA10")
#' connection <- DatabaseConnector::connect(connectionDetails)
#' }
#' @export
webApiConnectionDetails <- function(sourceKey,
                                    dbms = "postgresql",
                                    host = NULL,
                                    port = NULL,
                                    database = NULL,
                                    connectionString = NULL,
                                    extraSettings = NULL,
                                    pathToDriver = Sys.getenv("DATABASECONNECTOR_JAR_FOLDER"),
                                    webApiUrl = NULL,
                                    webApiKey = NULL) {
  if (dbms %in% c("sqlite", "sqlite extended", "duckdb")) {
    stopWith(
      sprintf("'%s' has no logins, so it cannot be used with WebAPI logins.", dbms),
      sprintf("« %s » n'a pas de comptes, donc pas de connexions fournies par WebAPI.", dbms)
    )
  }
  settings <- webApiSettings(webApiUrl, webApiKey)
  id <- digest::digest(list(settings, sourceKey), algo = "sha256")
  memory$setSettings(id, settings)

  # Now, so a missing permission is reported here and not in the middle of a job
  login <- getLogin(id, settings, sourceKey)
  if (is.null(connectionString)) {
    location <- databaseLocation(
      dbms,
      host = firstGiven(host, login$host),
      port = firstGiven(port, login$port),
      database = firstGiven(database, login$database),
      extraSettings = extraSettings,
      login = login
    )
  } else {
    location <- list(connectionString = connectionString)
  }
  if (dbms == "postgresql" && !is.null(location$connectionString)) {
    location$connectionString <- addSslMode(location$connectionString, sslMode(login))
  }
  createDetails(id, settings$url, sourceKey, dbms, location, pathToDriver)
}

# A function of its own, as DatabaseConnector keeps its variables: no secrets here.
# It evaluates the user and password again for every connection.
createDetails <- function(id, webApiUrl, sourceKey, dbms, location, pathToDriver) {
  for (argument in names(formals())) {
    force(get(argument))
  }
  DatabaseConnector::createConnectionDetails(
    dbms = dbms,
    user = loginForConnection(id, webApiUrl, sourceKey)$user,
    password = passwordForConnection(id, webApiUrl, sourceKey),
    server = location$server,
    port = location$port,
    extraSettings = location$extraSettings,
    connectionString = location$connectionString,
    pathToDriver = pathToDriver
  )
}

firstGiven <- function(value, default) {
  if (is.null(value)) default else value
}

# The server, port, extraSettings and connectionString arguments that
# DatabaseConnector needs for this platform
databaseLocation <- function(dbms, host, port, database, extraSettings, login) {
  if (!is.null(login$connectionString)) {
    return(list(connectionString = login$connectionString))
  }
  inServer <- dbms %in% c("postgresql", "redshift", "netezza", "oracle")
  if (dbms %in% c("bigquery", "snowflake", "spark") || is.null(host) || (inServer && is.null(database)) ||
    (dbms == "hive" && is.null(port))) {
    stopWith(
      sprintf("WebAPI did not say where the %s database is: give 'connectionString'.", dbms),
      sprintf("WebAPI n'a pas indiqué où se trouve la base %s : donnez « connectionString ».", dbms)
    )
  }
  if (dbms == "iris" && !is.null(database)) {
    # DatabaseConnector always uses the namespace USER without a connection string
    url <- sprintf("jdbc:IRIS://%s:%s/%s", host, firstGiven(port, 1972), database)
    return(list(connectionString = paste(c(url, extraSettings), collapse = ";")))
  }
  if (dbms == "postgresql") {
    extraSettings <- addSetting(extraSettings, "sslmode", sslMode(login), separator = "&")
  } else if (dbms %in% c("sql server", "synapse", "pdw")) {
    extraSettings <- addSetting(extraSettings, "databaseName", database, separator = ";")
  }
  list(
    server = if (inServer) paste(host, database, sep = "/") else host,
    port = port,
    extraSettings = extraSettings
  )
}

# Adds a setting, unless it is already there
addSetting <- function(extraSettings, name, value, separator) {
  if (is.null(value) || any(grepl(paste0("(^|[;&])", name, "="), extraSettings, ignore.case = TRUE))) {
    return(extraSettings)
  }
  paste(c(paste0(name, "=", value), extraSettings), collapse = separator)
}

# The strictest mode unless WebAPI says otherwise
sslMode <- function(login) {
  firstGiven(login$sslmode, "verify-full")
}

addSslMode <- function(connectionString, mode) {
  if (grepl("[?&]sslmode=", connectionString, ignore.case = TRUE)) {
    return(connectionString)
  }
  paste0(connectionString, if (grepl("?", connectionString, fixed = TRUE)) "&" else "?", "sslmode=", mode)
}
