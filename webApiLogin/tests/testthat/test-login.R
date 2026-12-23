# Requests to WebAPI are replaced, and nothing connects to a database.

answer <- function(..., expiresIn = 3600) {
  values <- list(
    user = "wda_joe",
    password = "a \"b\" é",
    expiresAt = format(Sys.time() + expiresIn, "%Y-%m-%dT%H:%M:%SZ", tz = "UTC")
  )
  jsonlite::toJSON(utils::modifyList(values, list(...)), auto_unbox = TRUE, digits = NA)
}

# Records the requests, and gives this answer
mockWebApi <- function(body, status = 200L, envir = parent.frame()) {
  clearWebApiLogins()
  withr::defer(clearWebApiLogins(), envir = envir)
  withr::local_envvar(
    WEBAPI_URL = "https://server.org/WebAPI/", WEBAPI_API_KEY = "my-key", LANGUAGE = "en",
    WEBAPI_DATA_ACCESS_CONFIG = "does-not-exist", .local_envir = envir
  )
  requests <- list()
  local_mocked_bindings(
    sendRequest = function(method, url, key) {
      requests[[length(requests) + 1]] <<- list(method = method, url = url, key = key)
      list(status = status, body = body)
    },
    .env = envir
  )
  function() requests
}

details <- function(...) {
  suppressMessages(webApiConnectionDetails("MY SOURCE", ..., pathToDriver = tempdir()))
}

test_that("The connection details hold the login and location from WebAPI", {
  requests <- mockWebApi(answer(host = "db.org", port = 5433, database = "cdm", sslmode = "verify-full"))
  result <- details()
  expect_s3_class(result, "ConnectionDetails")
  expect_equal(result$user(), "wda_joe")
  expect_equal(result$password(), "a \"b\" é")
  expect_equal(result$server(), "db.org/cdm")
  expect_equal(result$port(), 5433)
  expect_equal(result$extraSettings, "sslmode=verify-full")
  # One login for everything
  expect_equal(requests(), list(list(
    method = "POST", url = "https://server.org/WebAPI/data-access/MY%20SOURCE/db-credentials", key = "my-key"
  )))
})

test_that("The location can be given", {
  mockWebApi(answer(host = "db.org", port = 5433, database = "cdm", sslmode = "require"))
  result <- details(host = "postgresql", port = 5432, extraSettings = "loginTimeout=5")
  expect_equal(result$server(), "postgresql/cdm")
  expect_equal(result$port(), 5432)
  expect_equal(result$extraSettings, "sslmode=require&loginTimeout=5")
  expect_equal(details(extraSettings = "sslmode=disable")$extraSettings, "sslmode=disable")
  result <- details(connectionString = "jdbc:postgresql://x/y")
  expect_equal(result$connectionString(), "jdbc:postgresql://x/y?sslmode=require")
  result <- details(connectionString = "jdbc:postgresql://x/y?a=b")
  expect_equal(result$connectionString(), "jdbc:postgresql://x/y?a=b&sslmode=require")
  result <- details(connectionString = "jdbc:postgresql://x/y?sslmode=disable")
  expect_equal(result$connectionString(), "jdbc:postgresql://x/y?sslmode=disable")
  mockWebApi(answer(host = "h", database = "d"))
  expect_equal(details()$extraSettings, "sslmode=verify-full")
  expect_equal(result$user(), "wda_joe")
})

test_that("Every platform with logins is supported", {
  mockWebApi(answer(host = "h", port = 9, database = "d"))
  for (dbms in c("redshift", "netezza", "oracle")) {
    expect_equal(details(dbms = dbms)$server(), "h/d", label = dbms)
  }
  for (dbms in c("sql server", "synapse", "pdw")) {
    result <- details(dbms = dbms, extraSettings = "encrypt=true")
    expect_equal(result$server(), "h", label = dbms)
    expect_equal(result$extraSettings, "databaseName=d;encrypt=true", label = dbms)
  }
  for (dbms in c("impala", "hive")) {
    expect_equal(details(dbms = dbms)$server(), "h", label = dbms)
  }
  expect_equal(details(dbms = "iris")$connectionString(), "jdbc:IRIS://h:9/d")
  for (dbms in c("bigquery", "snowflake", "spark")) {
    expect_error(details(dbms = dbms), "give 'connectionString'", label = dbms)
    expect_equal(details(dbms = dbms, connectionString = "jdbc:x")$user(), "wda_joe", label = dbms)
  }
  expect_error(details(dbms = "duckdb"), "has no logins")

  mockWebApi(answer(connectionString = "jdbc:snowflake://h"))
  expect_equal(details(dbms = "snowflake")$connectionString(), "jdbc:snowflake://h")
})

test_that("An existing connection details object gets a new login when needed", {
  requests <- mockWebApi(answer(host = "h", database = "d", expiresIn = 3600))
  result <- details()
  result$user()
  expect_length(requests(), 1)

  later <- Sys.time() + 3400
  local_mocked_bindings(Sys.time = function() later, .package = "base")
  local_mocked_bindings(sendRequest = function(...) list(status = 200L, body = answer(user = "wda_new", password = "new")))
  expect_equal(suppressMessages(result$user()), "wda_new")
  expect_equal(result$password(), "new")
})

test_that("The user and password of a very short login belong together", {
  requests <- mockWebApi(answer(host = "h", database = "d", expiresIn = 60))
  result <- details()
  result$user()
  result$password()
  expect_length(requests(), 1)
})

test_that("The password belongs to the user even if the login is renewed in between", {
  start <- Sys.time()
  now <- start
  local_mocked_bindings(Sys.time = function() now, .package = "base")
  mockWebApi(answer(host = "h", database = "d"))
  result <- details()
  now <- start + 3290
  expect_equal(result$user(), "wda_joe")
  now <- start + 3320
  local_mocked_bindings(sendRequest = function(...) list(status = 200L, body = answer(user = "wda_new", password = "new")))
  expect_equal(result$password(), "a \"b\" é")
  expect_equal(suppressMessages(result$user()), "wda_new")
  expect_equal(result$password(), "new")
})

test_that("A wrong clock is reported", {
  mockWebApi(answer(host = "h", database = "d", expiresIn = -60))
  expect_error(details(), "check the clocks")
})

test_that("An error while renewing is shown, not only DatabaseConnector's own message", {
  mockWebApi(answer(host = "h", database = "d"))
  result <- details()
  mockWebApi("", status = 401L)
  expect_message(
    expect_error(DatabaseConnector::connect(result), "Unable to evaluate the 'user' argument"),
    "WebAPI did not accept the API key"
  )
})

test_that("Saved connection details hold no key or password, and work in a new session", {
  requests <- mockWebApi(answer(host = "h", database = "d", password = "db-secret"))
  result <- details(webApiKey = "key-secret")
  result$user()
  file <- withr::local_tempfile()
  saveRDS(result, file, ascii = TRUE)
  expect_false(any(grepl("key-secret|db-secret", readLines(file))))

  # As in a new session: nothing in memory
  clearWebApiLogins()
  local_mocked_bindings(memory = within(memory, getSettings <- function(id) NULL))
  saved <- readRDS(file)
  expect_equal(suppressMessages(saved$user()), "wda_joe")
  expect_equal(requests()[[2]]$key, "my-key")
})

test_that("Logins can be forgotten", {
  requests <- mockWebApi(answer(host = "h", database = "d"))
  result <- details()
  clearWebApiLogins()
  expect_message(result$user(), "Database login wda_joe from WebAPI for source MY SOURCE")
  expect_length(requests(), 2)
})

test_that("Unusable answers are refused", {
  for (expiresAt in list(1798000000000, "2099-12-23T12:00:00+02:00", "soon")) {
    mockWebApi(answer(host = "h", database = "d", expiresAt = expiresAt))
    expect_error(details(), "expiry time in UTC")
  }
  mockWebApi("<html>Welcome</html>")
  expect_error(details(), "Unexpected answer from WebAPI \\(200\\)")
})

test_that("Refusals say what to do, in the user's language", {
  mockWebApi('{"message": "Raison"}', status = 403L)
  expect_error(details(), "needs the DB_MAINTENANCE permission.* Raison")
  withr::local_envvar(LANGUAGE = "fr_CA:en")
  expect_error(details(), "doit avoir la permission DB_MAINTENANCE.* Raison")
  mockWebApi("", status = 401L)
  expect_error(details(), "did not accept the API key")
  mockWebApi("", status = 404L)
  expect_error(details(), "plugin is not installed")
  mockWebApi("<html>Bad gateway</html>", status = 502L)
  expect_error(details(), "\\(502\\)")
})

test_that("Settings come from the arguments, environment or config file", {
  requests <- mockWebApi(answer(host = "h", database = "d"))
  last <- function() requests()[[length(requests())]]
  details(webApiUrl = "https://other.org/WebAPI", webApiKey = "other\n")
  expect_match(last()$url, "^https://other.org/WebAPI/data-access/")
  expect_equal(last()$key, "other")

  config <- withr::local_tempfile(lines = c(
    "# comment", "api_key = \"from-file\"  # mine", "base_url='https://file.org/WebAPI'", "[table]", "api_key = \"no\""
  ))
  Sys.chmod(config, "600")
  withr::local_envvar(WEBAPI_URL = "", WEBAPI_API_KEY = "", WEBAPI_DATA_ACCESS_CONFIG = config)
  details()
  expect_match(last()$url, "^https://file.org/")
  expect_equal(last()$key, "from-file")
  Sys.chmod(config, "644")
  if (.Platform$OS.type == "unix") {
    expect_warning(details(), "chmod 600")
  }

  # Not read if it is not needed
  withr::with_envvar(c(WEBAPI_URL = "https://x.org", WEBAPI_API_KEY = "k"), {
    with_mocked_bindings(details(), readConfig = function(name) stop("unreadable"))
    expect_equal(last()$key, "k")
  })

  withr::with_envvar(c(WEBAPI_DATA_ACCESS_CONFIG = ""), {
    expect_match(configPath(), "webapi_data_access.toml$")
  })

  withr::local_envvar(WEBAPI_DATA_ACCESS_CONFIG = "does-not-exist")
  expect_error(details(), "No WebAPI setting 'webApiKey'")
})

test_that("An invalid key is not shown", {
  mockWebApi(answer())
  error <- expect_error(details(webApiKey = "my-secret\nkey"), "characters that are not allowed")
  expect_no_match(conditionMessage(error), "my-secret")
})

test_that("The key is only sent over https, or to this computer", {
  withr::local_envvar(LANGUAGE = "en")
  for (url in c("http://server.org/WebAPI", "http://localhost.evil.org/WebAPI", "ftp://localhost/WebAPI")) {
    expect_error(details(webApiUrl = url, webApiKey = "k"), "use an https:// URL")
  }
  expect_error(details(webApiUrl = "http://localhost:x@evil.org/WebAPI", webApiKey = "k"), "https://|valid")
  expect_error(details(webApiUrl = "server.org/WebAPI", webApiKey = "k"), "Not a valid WebAPI URL")
  # Nothing listens on port 1
  expect_error(details(webApiUrl = "http://localhost:1/WebAPI", webApiKey = "k"), "Cannot reach WebAPI")
})

test_that("Sources are listed", {
  requests <- mockWebApi('[{"sourceKey":"A","sourceName":"Aé","cdmSchema":"cdm","vocabSchema":null,"resultsSchema":"res"}]')
  sources <- listWebApiSources()
  expect_equal(sources, data.frame(
    sourceKey = "A", sourceName = "Aé", cdmSchema = "cdm", vocabSchema = NA_character_, resultsSchema = "res"
  ))
  expect_equal(requests()[[1]][c("method", "url")], list(method = "GET", url = "https://server.org/WebAPI/data-access/sources"))
  mockWebApi("[]")
  sources <- listWebApiSources()
  expect_equal(nrow(sources), 0)
  expect_named(sources, c("sourceKey", "sourceName", "cdmSchema", "vocabSchema", "resultsSchema"))
})
