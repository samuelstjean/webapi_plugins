# webApiLogin

Connect OHDSI R packages (Achilles, DataQualityDashboard, ...) to the database with a WebAPI API key instead of a database password.

The package asks WebAPI for a short-lived database login and gives it to the normal, unmodified [DatabaseConnector](https://github.com/OHDSI/DatabaseConnector). It only uses DatabaseConnector's public functions, so it works with version 6.4.0 and later.

## Requirements

- WebAPI with the **WebAPI Data Access** plugin (`../webapi_plugin`). Standard WebAPI cannot issue database logins.
- An API key of an account with the `DB_MAINTENANCE` permission and READ access to the source.
- A PostgreSQL source: the plugin does not issue logins for other databases yet. This package is ready for them.

## Use

```r
# From this folder: R CMD INSTALL .
library(webApiLogin)

listWebApiSources()
connectionDetails <- webApiConnectionDetails("SYNTHEA10")

connection <- DatabaseConnector::connect(connectionDetails)
Achilles::achilles(connectionDetails = connectionDetails, ...)
```

The API key and WebAPI address come from, in this order: the `webApiKey` and `webApiUrl` arguments, the environment variables `WEBAPI_API_KEY` and `WEBAPI_URL`, or `api_key` and `base_url` in `~/.config/webapi_data_access.toml` (the file the Python client uses). Never write the key in a script.

If this computer reaches the database under another name than WebAPI, as in Docker, give it: `webApiConnectionDetails("SYNTHEA10", host = "postgresql")`.

## Good to know

- Logins are kept in memory only, and renewed 5 minutes before they expire, also during a long job.
- If the database refuses a login before that, for example because it was revoked, run `clearWebApiLogins()`.
- The key is only sent over https, or to this computer.
- Messages are in French or English, by the language of the R session.

## Tests

```sh
Rscript -e 'testthat::test_local()'
```
No WebAPI or database is needed.
