# Messages in French or English, by the language of the R session.
tr <- function(en, fr) {
  settings <- Sys.getenv(c("LANGUAGE", "LC_ALL", "LC_MESSAGES", "LANG"))
  language <- c(settings[settings != ""], "en")[[1]]
  if (startsWith(tolower(language), "fr")) fr else en
}

stopWith <- function(en, fr) {
  stop(tr(en, fr), call. = FALSE)
}

configPath <- function() {
  path <- Sys.getenv("WEBAPI_DATA_ACCESS_CONFIG")
  path.expand(if (path == "") "~/.config/webapi_data_access.toml" else path)
}

# A top-level key = "value" of the config file shared with the Python client,
# or "" if there is none.
readConfig <- function(name) {
  path <- configPath()
  if (!file.exists(path)) {
    return("")
  }
  lines <- trimws(readLines(path, warn = FALSE, encoding = "UTF-8"))
  table <- grep("^\\[", lines)
  if (length(table) > 0) {
    lines <- lines[seq_len(table[1] - 1)]
  }
  pattern <- paste0("^", name, "\\s*=\\s*([\"'])(.*?)\\1\\s*(#.*)?$")
  line <- grep(pattern, lines, value = TRUE, perl = TRUE)
  if (length(line) == 0) {
    return("")
  }
  if (name == "api_key" && .Platform$OS.type == "unix" && bitwAnd(as.integer(file.mode(path)), 63L) != 0) {
    warning(tr(
      sprintf("Other users can read the API key in %s. Run: chmod 600 %s", path, path),
      sprintf("D'autres utilisateurs peuvent lire la clé d'API dans %s. Exécutez : chmod 600 %s", path, path)
    ), call. = FALSE)
  }
  sub(pattern, "\\2", line[1], perl = TRUE)
}

# The argument if given, else the environment variable, else the config file
setting <- function(value, argument, variable, configName) {
  sources <- list(function() value, function() Sys.getenv(variable), function() readConfig(configName))
  for (source in sources) {
    candidate <- source()
    if (!is.null(candidate) && !is.na(candidate) && candidate != "") {
      return(candidate)
    }
  }
  stopWith(
    sprintf("No WebAPI setting '%s': give it, or set %s, or %s in %s.", argument, variable, configName, configPath()),
    sprintf("Paramètre WebAPI « %s » absent : donnez-le, ou définissez %s, ou %s dans %s.", argument, variable, configName, configPath())
  )
}

webApiSettings <- function(webApiUrl, webApiKey) {
  key <- trimws(setting(webApiKey, "webApiKey", "WEBAPI_API_KEY", "api_key"))
  if (grepl("[^!-~]", key, perl = TRUE)) {
    # Java would show the key in its error message
    stopWith(
      "The WebAPI API key contains characters that are not allowed.",
      "La clé d'API WebAPI contient des caractères non permis."
    )
  }
  list(
    url = sub("/+$", "", setting(webApiUrl, "webApiUrl", "WEBAPI_URL", "base_url")),
    key = key
  )
}
