"use strict";

// ---------------------------------------------------------------------------- texts

const I18N = {
  en: {
    "title": "Download OMOP data",
    "subtitle": "Fetch the tables you have access to. They are saved privately on this server, ready to read in your notebook.",
    "key.title": "Your WebAPI API key",
    "key.label": "API key",
    "key.show": "Show",
    "key.hide": "Hide",
    "key.hint": "The key is only sent to the WebAPI server. It never appears in the code given at the end.",
    "key.remember": "Remember the key on this server (saved in {file}, readable only by you)",
    "key.saved_file": "A key is saved on this server: leave the field empty to use it.",
    "key.saved_env": "A key is set in your environment (WEBAPI_API_KEY): leave the field empty to use it.",
    "key.forget": "Forget the saved key",
    "key.forget_confirm": "Delete the saved API key from {file}?",
    "key.fetch": "Fetch my data sources",
    "source.title": "Choose a data source",
    "source.none": "Your account cannot read any data source. Ask an administrator for READ access.",
    "what.title": "Choose what to download",
    "recommended": "recommended",
    "who.title": "Who",
    "who.cohort": "The people in one cohort",
    "who.cohort_id": "Cohort",
    "who.cohort_hint": "The cohorts defined in Atlas, by number. A cohort must also be generated on this source in Atlas to have people in it.",
    "who.cohort_choose": "Choose a cohort…",
    "who.cohort_loading": "Loading the cohorts…",
    "who.cohort_none": "No cohort is defined in Atlas yet.",
    "who.cohort_people": "{n} people",
    "who.cohort_not_generated": "Not generated on this source (no people)",
    "who.cohort_none_generated": "No cohort is generated on this source yet: generate one in Atlas first, then reload this page.",
    "estimate.people": "{n} people.",
    "estimate.first": "{n} people. After your first download from this source, the page will also estimate the size and time of the next ones.",
    "estimate.full": "{n} people: about {size} on disk, and {time}, judging by your download of {date} from this source.",
    "estimate.minute": "less than a minute",
    "estimate.minutes": "{n} minutes",
    "estimate.hours": "{n} hours",
    "who.cohort_manual": "The list of cohorts could not be loaded ({detail}). Enter the cohort number instead (shown in the cohort's address and title in Atlas).",
    "who.all": "Every person in the source",
    "format.title": "Format",
    "format.events": "Simple: one table of events",
    "format.events_short": "Everything recorded for each person, in one table, with names instead of codes.",
    "format.tables": "Full: the OMOP tables",
    "format.tables_short": "The original OMOP CDM tables, every column. For people who know OMOP.",
    "format.why": "Why the simple format is suggested: it needs no knowledge of OMOP. Everything recorded for each person comes in a single table, sorted by person and date, with readable names instead of codes, so you can start your analysis right away. Choose the full format if you know OMOP, or need a detail the simple format leaves out.",
    "format.compare": "What is the difference?",
    "transfer.title": "Transfer format (advanced)",
    "transfer.arrow": "Arrow",
    "transfer.arrow_short": "Binary, column by column: the fastest, and the least memory while downloading.",
    "transfer.json": "JSON",
    "transfer.json_short": "Text: several times larger and slower. Only if Arrow fails on your network.",
    "transfer.why": "This is only how the data travels from WebAPI to this server. Either way you get the same Parquet files, read the same way. Arrow sends the data in its final binary form, so nothing has to be converted: it is faster and uses less memory. JSON spells every value out as text, so it is several times larger and must be converted on arrival; it exists for servers or networks where Arrow is not available. If the server has Arrow turned off, Arrow falls back to JSON by itself and the log says so.",
    "cmp.shape.label": "What you get",
    "cmp.shape.events": "One table, one row per event: a diagnosis, a drug, a lab result, a visit…",
    "cmp.shape.tables": "One table per OMOP table: person, condition_occurrence, measurement…",
    "cmp.codes.label": "Codes",
    "cmp.codes.events": "Replaced by names (“Type 2 diabetes mellitus”); the code is kept beside it",
    "cmp.codes.tables": "Concept ids (numbers); names on request",
    "cmp.columns.label": "Columns",
    "cmp.columns.events": "The same 14 columns for every kind of event: who, what, when, value, unit…",
    "cmp.columns.tables": "Every original column; they differ from table to table",
    "cmp.knowledge.label": "Knowledge needed",
    "cmp.knowledge.events": "None: ready to filter, count and plot",
    "cmp.knowledge.tables": "The OMOP CDM: joining tables, concept ids",
    "cmp.left_out.label": "Left out",
    "cmp.left_out.events": "Less-used details: times of day, providers and care sites, drug route and days’ supply, source concept ids…",
    "cmp.left_out.tables": "Nothing",
    "cmp.other.label": "Other tables",
    "cmp.other.events": "Patient data only",
    "cmp.other.tables": "Also the vocabulary and cohort tables",
    "events.title": "What to include",
    "events.hint": "Each category becomes rows of the events table, told apart by its domain column.",
    "events.count": "{n} categories selected",
    "cat.condition": "Diagnoses (conditions)",
    "cat.drug": "Medications",
    "cat.measurement": "Lab results and vital signs",
    "cat.procedure": "Procedures",
    "cat.observation": "Other clinical observations",
    "cat.visit": "Visits and hospital stays",
    "cat.visit_detail": "Visit details (units, transfers)",
    "cat.device": "Medical devices",
    "cat.specimen": "Specimens",
    "cat.death": "Death",
    "cat.episode": "Episodes (e.g. lines of cancer treatment)",
    "cat.observation_period": "Observation periods (when the person is covered by the data)",
    "cat.payer_plan": "Insurance coverage",
    "cat.note": "Clinical notes (full text, often larger than everything else together)",
    "cat.condition_era": "Condition eras (summaries of diagnoses)",
    "cat.drug_era": "Drug eras (summaries of medications)",
    "cat.dose_era": "Dose eras (summaries of doses)",
    "tables.title": "Choose the tables",
    "tables.hint": "Tables marked “patient” are fetched for the people chosen above; the others (vocabulary, cohorts) are always read whole.",
    "tables.all": "All",
    "tables.patient": "patient",
    "tables.readable": "In patient tables, replace concept codes by their names (gender_concept: “FEMALE” instead of gender_concept_id: 8532)",
    "tables.download": "Download",
    "tables.count": "{n} table(s) selected",
    "tables.none": "This source has no table you can read.",
    "group.cdm": "Clinical data (CDM)",
    "group.vocabulary": "Vocabulary",
    "group.results": "Results (cohorts)",
    "warn.no_cohort": "Every person in the source: this can take a long time and a lot of disk space.",
    "warn.large": "Very large table(s) selected: {names}. They can have tens of millions of rows.",
    "warn.cohort_invalid": "The cohort ID must be a whole number.",
    "warn.cohort_missing": "Choose a cohort, or “Every person in the source”.",
    "warn.notes": "Clinical notes are often larger than all the other data together.",
    "progress.title": "Progress",
    "progress.table": "Table",
    "progress.rows": "Rows",
    "progress.state": "State",
    "progress.log": "Log",
    "progress.cancel": "Cancel",
    "progress.persons": "{n} persons",
    "status.preparing": "Preparing…",
    "status.running": "Downloading… {percent}",
    "status.done": "Finished",
    "status.failed": "Failed",
    "status.cancelled": "Cancelled",
    "state.waiting": "waiting",
    "state.running": "downloading",
    "state.writing": "saving",
    "state.done": "done",
    "state.absent": "not found",
    "state.failed": "failed",
    "state.cancelled": "cancelled",
    "ev.start": "Download started: {count} table(s) from {source}.",
    "ev.start_cohort": "Download started: {count} table(s) from {source}, cohort {cohort}.",
    "ev.persons": "{count} persons to fetch.",
    "ev.no_persons": "No persons found (is the cohort generated on this source?): patient tables will be empty.",
    "ev.table_absent": "{table}: not in this source, or no rows. No file written.",
    "ev.retry": "Temporary problem, retrying automatically: {detail}",
    "ev.json_fallback": "The server has Arrow turned off and answers in JSON: the download is slower, the files are the same.",
    "ev.writing": "Saving the Parquet files…",
    "ev.done": "Finished: {rows} rows in {seconds} s, {size} on disk.",
    "ev.cancelling": "Cancelling… waiting for the requests in progress to end.",
    "ev.cancelled": "Download cancelled. Partial files were deleted.",
    "ev.error": "Failed: {message}",
    "err.details": "Details:",
    "err.no_key": "No API key. Enter your key in step 1.",
    "err.bad_key": "The server refused this API key. Check that it was copied whole, or ask for a new one.",
    "err.forbidden": "Access refused. Your account needs the DATA_ACCESS permission and READ access to this source: ask an administrator.",
    "err.not_found": "Not found on the server: the source or table may have been removed, or the WebAPI Data Access plugin is not installed.",
    "err.busy": "The server is busy (too many downloads at once). Try again in a few minutes.",
    "err.bad_request": "The WebAPI server rejected the request.",
    "err.server": "The WebAPI server failed while answering. Try again; if it keeps failing, contact an administrator.",
    "err.network": "Could not reach the WebAPI server. Check your connection, or try again later.",
    "err.disk": "Could not write the files: the disk may be full.",
    "err.config": "Your config file could not be read or written.",
    "err.invalid": "Invalid request.",
    "err.job_running": "A download is already running. Wait for it to finish, or cancel it.",
    "err.session": "Your Jupyter session refused the request. Reload the page; you may need to log in again.",
    "err.offline": "This page's server cannot be reached (your Jupyter server may have stopped). Reload the page.",
    "err.unknown": "Unexpected error.",
    "code.title": "Read the data in your notebook",
    "code.intro": "Paste this code in a notebook on this server, in your language, and run it. It loads every table of the download ({tables}) into memory, in a variable named data.",
    "code.label": "{lang} code",
    "code.copy": "Copy",
    "code.copied": "Copied!",
    "code.copy_failed": "Could not copy: select the text and copy it by hand.",
    "code.insert": "Insert into {name}",
    "code.insert_mismatch": "The open notebook runs {lang}: choose the {lang} tab to insert the line.",
    "code.insert_unsupported": "The open notebook does not run Python, R or Julia: copy the line instead.",
    "code.insert_failed": "No notebook is open: open one, then try again.",
    "code.intro_events": "Paste this code in a notebook on this server, in your language, and run it. It loads the events table into memory, in a variable named events: one row per event, sorted by person and date.",
    "code.intro_lazy": "Paste this code in a notebook on this server, in your language, and run it. It opens every table of the download ({tables}) without loading them, in a variable named data; you then load only the rows and columns you need.",
    "code.intro_lazy_events": "Paste this code in a notebook on this server, in your language, and run it. It opens the events table without loading it, in a variable named events, and shows its first rows; you then load only the rows and columns you need.",
    "read.title": "How to read the data",
    "read.lazy": "On demand",
    "read.lazy_short": "Nothing is loaded until you ask for it: memory stays small, even for a large download.",
    "read.eager": "Load everything",
    "read.eager_short": "Everything goes into memory at once: the simplest, for small downloads.",
    "read.why": "On demand opens the files and reads only what your query asks for: some columns, the rows of one domain or of some people. It works for downloads larger than your notebook's memory, and it is fast because Parquet files are organised for it. It takes one more step: you say what you want, then load it (the example below shows how). Load everything gives you ready data frames in one line, but needs memory for all of it, often 5 to 10 times the size on disk ({size} here); if it is more than your notebook has, the kernel stops.",
    "code.needs.lazy.python": "Uses the pyarrow and pandas packages, provided on this server (if missing, ask an administrator).",
    "code.needs.lazy.r": "Uses the arrow and dplyr packages, provided on this server (if missing, ask an administrator).",
    "code.needs.lazy.julia": "Uses the DuckDB and DataFrames packages, provided on this server (if missing, ask an administrator).",
    "code.use_lazy.python": "Each table is an Arrow dataset: nothing is loaded until you ask. to_table() loads what you ask for (filter= for rows, columns= for columns) as an Arrow table; add .to_pandas(types_mapper=pd.ArrowDtype) for a pandas DataFrame that shares the Arrow memory instead of copying it.",
    "code.use_lazy.r": "Each table is an Arrow dataset: dplyr verbs (filter, select, count…) run on the files, and collect() brings the result into a data frame.",
    "code.use_lazy.julia": "Each table is a view in the db database: write SQL to pick what you need, and DataFrame(...) loads only the result.",
    "code.use_lazy_events.python": "events is an Arrow dataset: nothing is loaded until you ask. to_table() loads what you ask for (filter= for rows, columns= for columns) as an Arrow table; add .to_pandas(types_mapper=pd.ArrowDtype) for a pandas DataFrame that shares the Arrow memory instead of copying it.",
    "code.use_lazy_events.r": "events is an Arrow dataset: dplyr verbs (filter, select, count…) run on the files, and collect() brings the result into a data frame.",
    "code.use_lazy_events.julia": "events is a view in the db database: write SQL to pick what you need, and DataFrame(...) loads only the result.",
    "code.needs.python": "Uses the pandas and pyarrow packages, provided on this server (if missing, ask an administrator).",
    "code.needs.r": "Uses the arrow package, provided on this server (if missing, ask an administrator).",
    "code.needs.julia": "Uses the Parquet2 and DataFrames packages, provided on this server (if missing, ask an administrator).",
    "code.use.python": "Then data[\"{table}\"] is a pandas DataFrame, and so on for each table.",
    "code.use.r": "Then data${table} is a data frame, and so on for each table.",
    "code.use.julia": "Then data[\"{table}\"] is a DataFrame, and so on for each table.",
    "code.use_events.python": "events is a pandas DataFrame. For example, the lab results only: events[events.domain == \"measurement\"]",
    "code.use_events.r": "events is a data frame. For example, the lab results only: subset(events, domain == \"measurement\")",
    "code.use_events.julia": "events is a DataFrame. For example, the lab results only: filter(:domain => ==(\"measurement\"), events)",
    "code.folder": "Files are in:",
    "code.private": "These files hold patient-level data. They stay in your private folder on this server until you delete them below. Do not copy them elsewhere.",
    "code.private_keep": "These files hold patient-level data. They stay in your private folder on this server until you delete them below, or at most {days} days. Do not copy them elsewhere.",
    "downloads.title": "Your downloads on this server",
    "downloads.empty": "None yet.",
    "downloads.show": "Show code",
    "downloads.delete": "Delete",
    "downloads.delete_confirm": "Delete this download ({tables})? The files will be gone for good.",
    "downloads.cohort": "cohort {id}",
    "downloads.expires": "deleted automatically on {date}",
    "downloads.keep": "Downloads made with this page are deleted automatically {days} days after they were made, so patient data does not pile up on the server.",
    "footer.server": "WebAPI server:",
    "snip.open_events": "Open the events without loading them: rows are read only when you ask.",
    "snip.open_tables": "Open every table without loading it: rows are read only when you ask.",
    "snip.open_tables_julia": "Open every table, as a view in the db database, without loading it.",
    "snip.example_labs": "For example, load only the lab results, as a data frame:",
    "snip.example_person": "For example, load the person table, as a data frame:",
    "snip.preview": "Show the first rows:",
    "snip.names": "The tables in this download:",
    "snip.load_events": "Load every event into memory:",
    "snip.load_tables": "Load every table into memory:",
    "snip.then_two_labs": "Then load only what you need, for example the lab results, in either form:",
    "snip.then_two_person": "Then load only what you need, for example two columns of the person table, in either form:",
    "snip.as_arrow": "- as an Arrow table:",
    "snip.as_pandas": "- or as a pandas DataFrame (light: it shares the Arrow memory, no copy):",
  },
  fr: {
    "title": "Télécharger des données OMOP",
    "subtitle": "Récupérez les tables auxquelles vous avez accès. Elles sont enregistrées en privé sur ce serveur, prêtes à lire dans votre notebook.",
    "key.title": "Votre clé d’API WebAPI",
    "key.label": "Clé d’API",
    "key.show": "Afficher",
    "key.hide": "Masquer",
    "key.hint": "La clé n’est envoyée qu’au serveur WebAPI. Elle n’apparaît jamais dans le code donné à la fin.",
    "key.remember": "Mémoriser la clé sur ce serveur (enregistrée dans {file}, lisible par vous seul)",
    "key.saved_file": "Une clé est enregistrée sur ce serveur : laissez le champ vide pour l’utiliser.",
    "key.saved_env": "Une clé est définie dans votre environnement (WEBAPI_API_KEY) : laissez le champ vide pour l’utiliser.",
    "key.forget": "Oublier la clé enregistrée",
    "key.forget_confirm": "Supprimer la clé d’API enregistrée dans {file} ?",
    "key.fetch": "Afficher mes sources de données",
    "source.title": "Choisissez une source de données",
    "source.none": "Votre compte ne peut lire aucune source de données. Demandez un accès en lecture (READ) à un administrateur.",
    "what.title": "Choisissez quoi télécharger",
    "recommended": "recommandé",
    "who.title": "Qui",
    "who.cohort": "Les personnes d’une cohorte",
    "who.cohort_id": "Cohorte",
    "who.cohort_hint": "Les cohortes définies dans Atlas, par numéro. Une cohorte doit aussi être générée sur cette source dans Atlas pour contenir des personnes.",
    "who.cohort_choose": "Choisissez une cohorte…",
    "who.cohort_loading": "Chargement des cohortes…",
    "who.cohort_none": "Aucune cohorte n’est encore définie dans Atlas.",
    "who.cohort_people": "{n} personnes",
    "who.cohort_not_generated": "Non générées sur cette source (aucune personne)",
    "who.cohort_none_generated": "Aucune cohorte n’est encore générée sur cette source : générez-en une dans Atlas, puis rechargez cette page.",
    "estimate.people": "{n} personnes.",
    "estimate.first": "{n} personnes. Après votre premier téléchargement depuis cette source, la page estimera aussi la taille et la durée des suivants.",
    "estimate.full": "{n} personnes : environ {size} sur disque, et {time}, d’après votre téléchargement du {date} depuis cette source.",
    "estimate.minute": "moins d’une minute",
    "estimate.minutes": "{n} minutes",
    "estimate.hours": "{n} heures",
    "who.cohort_manual": "La liste des cohortes n’a pas pu être chargée ({detail}). Entrez plutôt le numéro de la cohorte (visible dans l’adresse et le titre de la cohorte dans Atlas).",
    "who.all": "Toutes les personnes de la source",
    "format.title": "Format",
    "format.events": "Simple : une table d’événements",
    "format.events_short": "Tout ce qui est enregistré pour chaque personne, dans une seule table, avec des noms au lieu des codes.",
    "format.tables": "Complet : les tables OMOP",
    "format.tables_short": "Les tables originales du CDM OMOP, toutes les colonnes. Pour qui connaît OMOP.",
    "format.why": "Pourquoi le format simple est suggéré : il ne demande aucune connaissance d’OMOP. Tout ce qui est enregistré pour chaque personne arrive dans une seule table, triée par personne et par date, avec des noms lisibles au lieu des codes : vous pouvez commencer votre analyse tout de suite. Choisissez le format complet si vous connaissez OMOP, ou s’il vous faut un détail que le format simple laisse de côté.",
    "format.compare": "Quelle est la différence?",
    "transfer.title": "Format de transfert (avancé)",
    "transfer.arrow": "Arrow",
    "transfer.arrow_short": "Binaire, colonne par colonne : le plus rapide, et le moins de mémoire pendant le téléchargement.",
    "transfer.json": "JSON",
    "transfer.json_short": "Texte : plusieurs fois plus gros et plus lent. Seulement si Arrow échoue sur votre réseau.",
    "transfer.why": "Il s’agit seulement de la façon dont les données voyagent de WebAPI à ce serveur. Dans les deux cas, vous obtenez les mêmes fichiers Parquet, lus de la même façon. Arrow envoie les données sous leur forme binaire finale, sans conversion : c’est plus rapide et cela utilise moins de mémoire. JSON écrit chaque valeur en texte : c’est plusieurs fois plus gros et il faut le convertir à l’arrivée; il sert aux serveurs ou réseaux où Arrow n’est pas disponible. Si Arrow est désactivé sur le serveur, Arrow passe de lui-même à JSON et le journal l’indique.",
    "cmp.shape.label": "Ce que vous obtenez",
    "cmp.shape.events": "Une table, une ligne par événement : un diagnostic, un médicament, un résultat de laboratoire, une visite…",
    "cmp.shape.tables": "Une table par table OMOP : person, condition_occurrence, measurement…",
    "cmp.codes.label": "Codes",
    "cmp.codes.events": "Remplacés par des noms (« Type 2 diabetes mellitus »); le code est conservé à côté",
    "cmp.codes.tables": "Identifiants de concepts (nombres); noms sur demande",
    "cmp.columns.label": "Colonnes",
    "cmp.columns.events": "Les mêmes 14 colonnes pour tous les types d’événements : qui, quoi, quand, valeur, unité…",
    "cmp.columns.tables": "Toutes les colonnes originales; elles diffèrent d’une table à l’autre",
    "cmp.knowledge.label": "Connaissances requises",
    "cmp.knowledge.events": "Aucune : prête à filtrer, compter et tracer",
    "cmp.knowledge.tables": "Le CDM OMOP : jointures entre tables, identifiants de concepts",
    "cmp.left_out.label": "Laissé de côté",
    "cmp.left_out.events": "Les détails moins utilisés : heures, professionnels et lieux de soins, voie d’administration et durée d’approvisionnement des médicaments, concepts sources…",
    "cmp.left_out.tables": "Rien",
    "cmp.other.label": "Autres tables",
    "cmp.other.events": "Données patient seulement",
    "cmp.other.tables": "Aussi les tables de vocabulaire et de cohortes",
    "events.title": "Quoi inclure",
    "events.hint": "Chaque catégorie devient des lignes de la table d’événements, distinguées par la colonne domain.",
    "events.count": "{n} catégories sélectionnées",
    "cat.condition": "Diagnostics (conditions)",
    "cat.drug": "Médicaments",
    "cat.measurement": "Résultats de laboratoire et signes vitaux",
    "cat.procedure": "Interventions",
    "cat.observation": "Autres observations cliniques",
    "cat.visit": "Visites et séjours hospitaliers",
    "cat.visit_detail": "Détails des visites (unités, transferts)",
    "cat.device": "Dispositifs médicaux",
    "cat.specimen": "Spécimens",
    "cat.death": "Décès",
    "cat.episode": "Épisodes (p. ex. lignes de traitement du cancer)",
    "cat.observation_period": "Périodes d’observation (quand la personne est couverte par les données)",
    "cat.payer_plan": "Couverture d’assurance",
    "cat.note": "Notes cliniques (texte intégral, souvent plus volumineux que tout le reste)",
    "cat.condition_era": "Ères de conditions (résumés des diagnostics)",
    "cat.drug_era": "Ères de médicaments (résumés des médicaments)",
    "cat.dose_era": "Ères de doses (résumés des doses)",
    "tables.title": "Choisissez les tables",
    "tables.hint": "Les tables marquées « patient » sont récupérées pour les personnes choisies plus haut; les autres (vocabulaire, cohortes) sont toujours lues en entier.",
    "tables.all": "Toutes",
    "tables.patient": "patient",
    "tables.readable": "Dans les tables patient, remplacer les codes de concepts par leur nom (gender_concept : « FEMALE » au lieu de gender_concept_id : 8532)",
    "tables.download": "Télécharger",
    "tables.count": "{n} table(s) sélectionnée(s)",
    "tables.none": "Cette source n’a aucune table que vous pouvez lire.",
    "group.cdm": "Données cliniques (CDM)",
    "group.vocabulary": "Vocabulaire",
    "group.results": "Résultats (cohortes)",
    "warn.no_cohort": "Toutes les personnes de la source : cela peut prendre beaucoup de temps et d’espace disque.",
    "warn.large": "Table(s) très volumineuse(s) sélectionnée(s) : {names}. Elles peuvent compter des dizaines de millions de lignes.",
    "warn.cohort_invalid": "Le numéro de cohorte doit être un nombre entier.",
    "warn.cohort_missing": "Choisissez une cohorte, ou « Toutes les personnes de la source ».",
    "warn.notes": "Les notes cliniques sont souvent plus volumineuses que toutes les autres données réunies.",
    "progress.title": "Progression",
    "progress.table": "Table",
    "progress.rows": "Lignes",
    "progress.state": "État",
    "progress.log": "Journal",
    "progress.cancel": "Annuler",
    "progress.persons": "{n} personnes",
    "status.preparing": "Préparation…",
    "status.running": "Téléchargement… {percent}",
    "status.done": "Terminé",
    "status.failed": "Échec",
    "status.cancelled": "Annulé",
    "state.waiting": "en attente",
    "state.running": "téléchargement",
    "state.writing": "enregistrement",
    "state.done": "terminé",
    "state.absent": "introuvable",
    "state.failed": "échec",
    "state.cancelled": "annulé",
    "ev.start": "Téléchargement commencé : {count} table(s) de {source}.",
    "ev.start_cohort": "Téléchargement commencé : {count} table(s) de {source}, cohorte {cohort}.",
    "ev.persons": "{count} personnes à récupérer.",
    "ev.no_persons": "Aucune personne trouvée (la cohorte est-elle générée sur cette source?) : les tables patient seront vides.",
    "ev.table_absent": "{table} : absente de cette source, ou sans lignes. Aucun fichier écrit.",
    "ev.retry": "Problème temporaire, nouvel essai automatique : {detail}",
    "ev.json_fallback": "Arrow est désactivé sur le serveur, qui répond en JSON : le téléchargement est plus lent, les fichiers sont les mêmes.",
    "ev.writing": "Enregistrement des fichiers Parquet…",
    "ev.done": "Terminé : {rows} lignes en {seconds} s, {size} sur le disque.",
    "ev.cancelling": "Annulation… en attente de la fin des requêtes en cours.",
    "ev.cancelled": "Téléchargement annulé. Les fichiers partiels ont été supprimés.",
    "ev.error": "Échec : {message}",
    "err.details": "Détails :",
    "err.no_key": "Aucune clé d’API. Entrez votre clé à l’étape 1.",
    "err.bad_key": "Le serveur a refusé cette clé d’API. Vérifiez qu’elle a été copiée en entier, ou demandez-en une nouvelle.",
    "err.forbidden": "Accès refusé. Votre compte doit avoir la permission DATA_ACCESS et l’accès en lecture (READ) à cette source : demandez-les à un administrateur.",
    "err.not_found": "Introuvable sur le serveur : la source ou la table a peut-être été retirée, ou le plugin WebAPI Data Access n’est pas installé.",
    "err.busy": "Le serveur est occupé (trop de téléchargements à la fois). Réessayez dans quelques minutes.",
    "err.bad_request": "Le serveur WebAPI a rejeté la requête.",
    "err.server": "Le serveur WebAPI a échoué en répondant. Réessayez; si l’erreur persiste, contactez un administrateur.",
    "err.network": "Impossible de joindre le serveur WebAPI. Vérifiez votre connexion, ou réessayez plus tard.",
    "err.disk": "Impossible d’écrire les fichiers : le disque est peut-être plein.",
    "err.config": "Votre fichier de configuration n’a pas pu être lu ou écrit.",
    "err.invalid": "Requête invalide.",
    "err.job_running": "Un téléchargement est déjà en cours. Attendez qu’il se termine, ou annulez-le.",
    "err.session": "Votre session Jupyter a refusé la requête. Rechargez la page; vous devrez peut-être vous reconnecter.",
    "err.offline": "Le serveur de cette page est injoignable (votre serveur Jupyter s’est peut-être arrêté). Rechargez la page.",
    "err.unknown": "Erreur inattendue.",
    "code.title": "Lire les données dans votre notebook",
    "code.intro": "Collez ce code dans un notebook sur ce serveur, dans votre langage, et exécutez-le. Il charge en mémoire toutes les tables du téléchargement ({tables}), dans une variable nommée data.",
    "code.label": "Code {lang}",
    "code.copy": "Copier",
    "code.copied": "Copié!",
    "code.copy_failed": "Copie impossible : sélectionnez le texte et copiez-le à la main.",
    "code.insert": "Insérer dans {name}",
    "code.insert_mismatch": "Le notebook ouvert utilise {lang} : choisissez l’onglet {lang} pour insérer la ligne.",
    "code.insert_unsupported": "Le notebook ouvert n’utilise ni Python, ni R, ni Julia : copiez plutôt la ligne.",
    "code.insert_failed": "Aucun notebook n’est ouvert : ouvrez-en un, puis réessayez.",
    "code.intro_events": "Collez ce code dans un notebook sur ce serveur, dans votre langage, et exécutez-le. Il charge en mémoire la table d’événements, dans une variable nommée events : une ligne par événement, triée par personne et par date.",
    "code.intro_lazy": "Collez ce code dans un notebook sur ce serveur, dans votre langage, et exécutez-le. Il ouvre toutes les tables du téléchargement ({tables}) sans les charger, dans une variable nommée data; vous chargez ensuite seulement les lignes et colonnes utiles.",
    "code.intro_lazy_events": "Collez ce code dans un notebook sur ce serveur, dans votre langage, et exécutez-le. Il ouvre la table d’événements sans la charger, dans une variable nommée events, et en montre les premières lignes; vous chargez ensuite seulement les lignes et colonnes utiles.",
    "read.title": "Comment lire les données",
    "read.lazy": "À la demande",
    "read.lazy_short": "Rien n’est chargé avant que vous le demandiez : la mémoire reste petite, même pour un gros téléchargement.",
    "read.eager": "Tout charger",
    "read.eager_short": "Tout va en mémoire d’un coup : le plus simple, pour les petits téléchargements.",
    "read.why": "À la demande ouvre les fichiers et ne lit que ce que votre requête demande : quelques colonnes, les lignes d’un domaine ou de certaines personnes. Cela fonctionne pour des téléchargements plus gros que la mémoire de votre notebook, et c’est rapide, car les fichiers Parquet sont organisés pour cela. Il faut une étape de plus : dire ce que vous voulez, puis le charger (l’exemple ci-dessous montre comment). Tout charger donne des data frames prêts en une ligne, mais demande de la mémoire pour tout, souvent 5 à 10 fois la taille sur disque ({size} ici); si c’est plus que ce qu’a votre notebook, le noyau s’arrête.",
    "code.needs.lazy.python": "Utilise les paquets pyarrow et pandas, fournis sur ce serveur (s’ils manquent, demandez à un administrateur).",
    "code.needs.lazy.r": "Utilise les paquets arrow et dplyr, fournis sur ce serveur (s’ils manquent, demandez à un administrateur).",
    "code.needs.lazy.julia": "Utilise les paquets DuckDB et DataFrames, fournis sur ce serveur (s’ils manquent, demandez à un administrateur).",
    "code.use_lazy.python": "Chaque table est un jeu de données Arrow : rien n’est chargé avant que vous le demandiez. to_table() charge ce que vous demandez (filter= pour les lignes, columns= pour les colonnes) en table Arrow; ajoutez .to_pandas(types_mapper=pd.ArrowDtype) pour obtenir un DataFrame pandas qui partage la mémoire d’Arrow au lieu de la copier.",
    "code.use_lazy.r": "Chaque table est un jeu de données Arrow : les verbes dplyr (filter, select, count…) s’exécutent sur les fichiers, et collect() ramène le résultat dans un data frame.",
    "code.use_lazy.julia": "Chaque table est une vue de la base db : écrivez du SQL pour choisir ce qu’il faut, et DataFrame(...) ne charge que le résultat.",
    "code.use_lazy_events.python": "events est un jeu de données Arrow : rien n’est chargé avant que vous le demandiez. to_table() charge ce que vous demandez (filter= pour les lignes, columns= pour les colonnes) en table Arrow; ajoutez .to_pandas(types_mapper=pd.ArrowDtype) pour obtenir un DataFrame pandas qui partage la mémoire d’Arrow au lieu de la copier.",
    "code.use_lazy_events.r": "events est un jeu de données Arrow : les verbes dplyr (filter, select, count…) s’exécutent sur les fichiers, et collect() ramène le résultat dans un data frame.",
    "code.use_lazy_events.julia": "events est une vue de la base db : écrivez du SQL pour choisir ce qu’il faut, et DataFrame(...) ne charge que le résultat.",
    "code.needs.python": "Utilise les paquets pandas et pyarrow, fournis sur ce serveur (s’ils manquent, demandez à un administrateur).",
    "code.needs.r": "Utilise le paquet arrow, fourni sur ce serveur (s’il manque, demandez à un administrateur).",
    "code.needs.julia": "Utilise les paquets Parquet2 et DataFrames, fournis sur ce serveur (s’ils manquent, demandez à un administrateur).",
    "code.use.python": "Ensuite, data[\"{table}\"] est un DataFrame pandas, et ainsi de suite pour chaque table.",
    "code.use.r": "Ensuite, data${table} est un data frame, et ainsi de suite pour chaque table.",
    "code.use.julia": "Ensuite, data[\"{table}\"] est un DataFrame, et ainsi de suite pour chaque table.",
    "code.use_events.python": "events est un DataFrame pandas. Par exemple, les résultats de laboratoire seulement : events[events.domain == \"measurement\"]",
    "code.use_events.r": "events est un data frame. Par exemple, les résultats de laboratoire seulement : subset(events, domain == \"measurement\")",
    "code.use_events.julia": "events est un DataFrame. Par exemple, les résultats de laboratoire seulement : filter(:domain => ==(\"measurement\"), events)",
    "code.folder": "Les fichiers sont dans :",
    "code.private": "Ces fichiers contiennent des données au niveau du patient. Ils restent dans votre dossier privé sur ce serveur jusqu’à ce que vous les supprimiez ci-dessous. Ne les copiez pas ailleurs.",
    "code.private_keep": "Ces fichiers contiennent des données au niveau du patient. Ils restent dans votre dossier privé sur ce serveur jusqu’à ce que vous les supprimiez ci-dessous, ou au plus {days} jours. Ne les copiez pas ailleurs.",
    "downloads.title": "Vos téléchargements sur ce serveur",
    "downloads.empty": "Aucun pour l’instant.",
    "downloads.show": "Afficher le code",
    "downloads.delete": "Supprimer",
    "downloads.delete_confirm": "Supprimer ce téléchargement ({tables})? Les fichiers seront définitivement effacés.",
    "downloads.cohort": "cohorte {id}",
    "downloads.expires": "supprimé automatiquement le {date}",
    "downloads.keep": "Les téléchargements faits avec cette page sont supprimés automatiquement {days} jours après leur création, pour que les données de patients ne s’accumulent pas sur le serveur.",
    "footer.server": "Serveur WebAPI :",
    "snip.open_events": "Ouvrir les événements sans les charger : les lignes ne sont lues qu’à la demande.",
    "snip.open_tables": "Ouvrir chaque table sans la charger : les lignes ne sont lues qu’à la demande.",
    "snip.open_tables_julia": "Ouvrir chaque table, comme vue de la base db, sans la charger.",
    "snip.example_labs": "Par exemple, charger seulement les résultats de laboratoire, en data frame :",
    "snip.example_person": "Par exemple, charger la table person, en data frame :",
    "snip.preview": "Afficher les premières lignes :",
    "snip.names": "Les tables de ce téléchargement :",
    "snip.load_events": "Charger tous les événements en mémoire :",
    "snip.load_tables": "Charger toutes les tables en mémoire :",
    "snip.then_two_labs": "Ensuite, chargez seulement ce qu’il faut, par exemple les résultats de laboratoire, sous l’une ou l’autre forme :",
    "snip.then_two_person": "Ensuite, chargez seulement ce qu’il faut, par exemple deux colonnes de la table person, sous l’une ou l’autre forme :",
    "snip.as_arrow": "- en table Arrow :",
    "snip.as_pandas": "- ou en DataFrame pandas (léger : il partage la mémoire d’Arrow, sans copie) :",
  },
};

const LANGUAGES = { python: "Python", r: "R", julia: "Julia" };
const GROUP_ORDER = ["cdm", "vocabulary", "results"];
// Tables that commonly hold tens of millions of rows.
const LARGE_TABLES = new Set(["concept", "concept_relationship", "concept_ancestor",
                              "concept_synonym", "drug_strength"]);

// ---------------------------------------------------------------------------- state

const $ = (id) => document.getElementById(id);
const XSRF = document.querySelector('meta[name="xsrf-token"]').content;

const state = {
  lang: pickLanguage(),
  config: null,          // from api/state
  sources: [],
  source: null,
  groups: null,          // {group: [{name, person}]}
  selected: new Set(),   // tables of the full format
  format: "events",      // "events" (simple) or "tables" (full)
  who: "cohort",         // "cohort" or "all"
  cohorts: null,         // [{id, name, persons}] from Atlas; "loading"; or {error} if they could not be listed
  cohortChoice: "",      // the cohort picked in the list, kept while the list reloads
  counted: false,        // persons per cohort known for the chosen source
  sourcePersons: null,   // people in the chosen source, if known
  basis: {},             // {events|tables: {persons, bytes, seconds, date}}: the last download, for estimates
  transfer: "arrow",     // "arrow" or "json": how data travels from WebAPI
  read: localStorage.getItem("data-access-ui-read") === "eager" ? "eager" : "lazy",
  include: new Set(),    // categories of the simple format
  jobId: null,
  job: null,             // last snapshot
  events: [],
  code: null,            // {path, tables}
  codeLang: localStorage.getItem("data-access-ui-code") in LANGUAGES ? localStorage.getItem("data-access-ui-code") : "python",
  downloads: [],
  notebook: null,        // in JupyterLab: {name, language} of the open notebook, or null
};

// Inside JupyterLab's drawer (see ../../labextension): compact layout, and
// messages with the extension. Only the parent window of this page, on the
// same origin, is listened to and written to.
const EMBEDDED = new URLSearchParams(location.search).has("embed") && window.parent !== window;
const MESSAGE_SOURCE = "data-access-ui";

function toParent(message) {
  if (EMBEDDED) window.parent.postMessage({ source: MESSAGE_SOURCE, ...message }, location.origin);
}

function fromParent(event) {
  if (event.origin !== location.origin || event.source !== window.parent) return;
  const data = event.data;
  if (!data || data.source !== MESSAGE_SOURCE) return;
  if (data.type === "context") {
    state.notebook = data.notebook ? { name: data.notebook, language: data.language || null } : null;
    // Show the line in the notebook's language (not remembered: it follows the notebook).
    if (state.notebook && state.notebook.language in LANGUAGES) state.codeLang = state.notebook.language;
    // JupyterLab's language, unless the user chose one in this page.
    if (data.locale in I18N && !localStorage.getItem("data-access-ui-lang") && data.locale !== state.lang) {
      state.lang = data.locale;
      applyLanguage();
    }
    renderCode();
  } else if (data.type === "insert-result" && !data.ok) {
    $("insert-note").textContent = t("code.insert_failed");
    $("insert-note").hidden = false;
  }
}

function pickLanguage() {
  const saved = localStorage.getItem("data-access-ui-lang");
  if (saved in I18N) return saved;
  return (navigator.language || "en").toLowerCase().startsWith("fr") ? "fr" : "en";
}

function t(key, params = {}) {
  const text = I18N[state.lang][key] ?? I18N.en[key] ?? key;
  return text.replace(/\{(\w+)\}/g, (match, name) => (name in params ? String(params[name]) : match));
}

const number = (n) => new Intl.NumberFormat(state.lang === "fr" ? "fr-CA" : "en-CA").format(n);

function el(tag, attributes = {}, ...children) {
  const node = document.createElement(tag);
  for (const [name, value] of Object.entries(attributes)) {
    if (name === "text") node.textContent = value;
    else if (name.startsWith("on")) node.addEventListener(name.slice(2), value);
    else if (value === true) node.setAttribute(name, "");
    else if (value !== false && value != null) node.setAttribute(name, value);
  }
  node.append(...children);
  return node;
}

// ---------------------------------------------------------------------------- server calls

class ApiError extends Error {
  constructor(code, detail) {
    super(code);
    this.code = code;
    this.detail = detail || "";
  }
}

async function api(method, path, body) {
  const options = { method, headers: { "X-XSRFToken": XSRF }, credentials: "same-origin" };
  if (body !== undefined) {
    options.headers["Content-Type"] = "application/json";
    options.body = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch(path, options);
  } catch (error) {
    throw new ApiError("offline", String(error));
  }
  let data = null;
  try {
    data = await response.json();
  } catch {
    // not JSON: a login page or a proxy error
  }
  if (!response.ok) {
    const error = data && data.error;
    if (error) throw new ApiError(error.code, error.detail);
    const code = response.status === 403 || response.status === 401 ? "session" : "unknown";
    throw new ApiError(code, `${response.status} ${response.statusText} ${(data && data.message) || ""}`.trim());
  }
  return data;
}

function showError(box, error) {
  if (!error) {
    box.hidden = true;
    delete box.dataset.code;
    return;
  }
  box.dataset.code = error.code;
  box.dataset.detail = error.detail || "";
  renderError(box);
}

function renderError(box) {
  if (!box.dataset.code) return;
  box.replaceChildren(el("strong", { text: "⚠ " + t("err." + box.dataset.code) }));
  if (!(("err." + box.dataset.code) in I18N.en)) box.firstChild.textContent = "⚠ " + t("err.unknown");
  if (box.dataset.detail) {
    box.append(el("div", { class: "detail", text: `${t("err.details")} ${box.dataset.detail}` }));
  }
  box.hidden = false;
}

function busy(id, on) {
  $(id).hidden = !on;
}

// ---------------------------------------------------------------------------- step 1: key

function keyBody(extra = {}) {
  return { api_key: $("api-key").value.trim(), ...extra };
}

async function loadState() {
  try {
    state.config = await api("GET", "api/state");
  } catch (error) {
    showError($("key-error"), error);
    return;
  }
  renderKeyNotice();
  renderDownloads();
  $("server-url").textContent = state.config.server;
  state.include = new Set(state.config.categories.filter((c) => c.default).map((c) => c.name));
  renderCategories();
  if (state.config.job) {
    $("step-progress").hidden = false;
    startPolling(state.config.job);
  }
}

function renderKeyNotice() {
  const where = state.config && state.config.key;
  $("key-saved").hidden = !where;
  $("key-saved-text").textContent = where === "env" ? t("key.saved_env") : t("key.saved_file");
  $("forget-key").hidden = where !== "file";
  $("remember-text").textContent = t("key.remember", { file: state.config ? state.config.config_file : "~/.config" });
}

async function fetchSources() {
  showError($("key-error"), null);
  busy("sources-busy", true);
  $("fetch-sources").disabled = true;
  try {
    const remember = $("remember").checked;
    state.sources = await api("POST", "api/sources", keyBody({ remember }));
    if (remember && $("api-key").value.trim()) {
      $("api-key").value = "";
      $("remember").checked = false;
      state.config = await api("GET", "api/state");
      renderKeyNotice();
    }
  } catch (error) {
    showError($("key-error"), error);
    return;
  } finally {
    busy("sources-busy", false);
    $("fetch-sources").disabled = false;
  }
  state.source = null;
  state.groups = null;
  $("step-tables").hidden = true;
  renderSources();
  $("step-source").hidden = false;
  if (state.sources.length === 1) chooseSource(state.sources[0].key);
}

async function forgetKey() {
  if (!confirm(t("key.forget_confirm", { file: state.config.config_file }))) return;
  try {
    await api("DELETE", "api/key");
    state.config = await api("GET", "api/state");
    renderKeyNotice();
  } catch (error) {
    showError($("key-error"), error);
  }
}

// ---------------------------------------------------------------------------- step 2: source

function renderSources() {
  const box = $("sources");
  box.querySelectorAll("label").forEach((node) => node.remove());
  $("no-sources").hidden = state.sources.length > 0;
  for (const source of state.sources) {
    const input = el("input", { type: "radio", name: "source", value: source.key,
                                onchange: () => chooseSource(source.key) });
    input.checked = source.key === state.source;
    const label = el("label", {}, input, el("span", { text: source.name }));
    if (source.name !== source.key) label.append(el("span", { class: "key", text: source.key }));
    box.append(label);
  }
}

async function chooseSource(key) {
  state.source = key;
  renderSources();
  showError($("source-error"), null);
  busy("tables-busy", true);
  try {
    state.groups = await api("POST", "api/tables", keyBody({ source: key }));
  } catch (error) {
    showError($("source-error"), error);
    $("step-tables").hidden = true;
    return;
  } finally {
    busy("tables-busy", false);
  }
  state.selected.clear();
  renderTables();
  $("step-tables").hidden = false;
  loadCohorts();  // counted again for each source
}

/** Atlas's cohorts, with how many people each has on the chosen source. */
async function loadCohorts() {
  state.cohorts = "loading";
  state.counted = false;
  state.sourcePersons = null;
  state.basis = {};
  renderCohorts();
  const source = state.source;
  try {
    const answer = await api("POST", "api/cohorts", keyBody({ source }));
    if (source !== state.source) return;  // another source was chosen meanwhile
    state.cohorts = answer.cohorts;
    state.counted = answer.counted;
    state.sourcePersons = answer.persons;
    state.basis = answer.basis || {};
  } catch (error) {
    if (source !== state.source) return;
    state.cohorts = { error };
  }
  renderCohorts();
  renderTableWarnings();
  renderDownloads();
}

function cohortLabel(cohort) {
  return cohort.name ? `${cohort.id} · ${cohort.name}` : String(cohort.id);
}

function renderCohorts() {
  const select = $("cohort");
  const listed = Array.isArray(state.cohorts);
  const failed = Boolean(state.cohorts && state.cohorts.error);
  const chosen = state.cohortChoice;
  select.hidden = failed;
  select.disabled = !listed || state.cohorts.length === 0;
  const first = state.cohorts === "loading" ? t("who.cohort_loading")
    : listed && !state.cohorts.length ? t("who.cohort_none") : t("who.cohort_choose");
  const option = (c, disabled) => el("option", { value: String(c.id), disabled,
    text: c.persons ? `${cohortLabel(c)} · ${t("who.cohort_people", { n: number(c.persons) })}` : cohortLabel(c) });
  const options = [el("option", { value: "", text: first })];
  let usable = listed ? state.cohorts : [];
  if (listed && state.counted) {
    // Cohorts with people on this source first; the others greyed out, in their own group.
    usable = state.cohorts.filter((c) => c.persons > 0);
    const empty = state.cohorts.filter((c) => !c.persons);
    options.push(...usable.map((c) => option(c, false)));
    if (empty.length) {
      options.push(el("optgroup", { label: t("who.cohort_not_generated") }, ...empty.map((c) => option(c, true))));
    }
  } else {
    options.push(...usable.map((c) => option(c, false)));
  }
  select.replaceChildren(...options);
  select.value = usable.some((c) => String(c.id) === chosen) ? chosen : "";
  $("cohort-none-generated").hidden = !(listed && state.counted && state.cohorts.length > 0 && usable.length === 0);
  $("cohort-manual-box").hidden = !failed;
  if (failed) {
    const error = state.cohorts.error;
    $("cohort-manual-note").textContent = t("who.cohort_manual", { detail: t("err." + error.code) });
  }
}

// ---------------------------------------------------------------------------- step 3: tables

function orderedGroups() {
  const names = Object.keys(state.groups || {}).filter((g) => state.groups[g].length);
  return names.sort((a, b) => (GROUP_ORDER.indexOf(a) + 1 || 99) - (GROUP_ORDER.indexOf(b) + 1 || 99));
}

function renderTables() {
  const container = $("table-groups");
  container.replaceChildren();
  const groups = orderedGroups();
  if (!groups.length) container.append(el("p", { class: "hint", text: t("tables.none") }));
  for (const group of groups) {
    const tables = state.groups[group];
    const all = el("input", { type: "checkbox", onchange: (event) => {
      tables.forEach((table) => (event.target.checked ? state.selected.add(table.name) : state.selected.delete(table.name)));
      renderTables();
    } });
    const chosen = tables.filter((table) => state.selected.has(table.name)).length;
    all.checked = chosen === tables.length;
    all.indeterminate = chosen > 0 && chosen < tables.length;
    const title = I18N.en["group." + group] ? t("group." + group) : group;
    const head = el("div", { class: "group-head" },
      el("label", {}, all, el("span", { text: `${title} — ${t("tables.all")} (${tables.length})` })));
    const items = el("div", { class: "group-items" });
    for (const table of tables) {
      const box = el("input", { type: "checkbox", value: table.name, onchange: (event) => {
        event.target.checked ? state.selected.add(table.name) : state.selected.delete(table.name);
        renderTables();
      } });
      box.checked = state.selected.has(table.name);
      const label = el("label", {}, box, el("span", { text: table.name }));
      if (table.person) label.append(el("span", { class: "badge", text: t("tables.patient") }));
      items.append(label);
    }
    container.append(el("div", { class: "group" }, head, items));
  }
  renderTableWarnings();
}

function selectedTables() {
  const order = [];
  for (const group of orderedGroups()) {
    for (const table of state.groups[group]) if (state.selected.has(table.name)) order.push(table);
  }
  return order;
}

// Most used first; categories the server adds later go at the end.
const CATEGORY_ORDER = ["condition", "drug", "measurement", "procedure", "observation", "visit",
  "visit_detail", "death", "device", "specimen", "episode", "observation_period", "payer_plan",
  "note", "condition_era", "drug_era", "dose_era"];

function orderedCategories() {
  const rank = (name) => (CATEGORY_ORDER.indexOf(name) + 1) || 99;
  return [...((state.config && state.config.categories) || [])].sort((a, b) => rank(a.name) - rank(b.name));
}

function renderCategories() {
  const container = $("categories");
  container.replaceChildren();
  for (const category of orderedCategories()) {
    const box = el("input", { type: "checkbox", value: category.name, onchange: (event) => {
      event.target.checked ? state.include.add(category.name) : state.include.delete(category.name);
      renderTableWarnings();
    } });
    box.checked = state.include.has(category.name);
    const text = I18N.en["cat." + category.name] ? t("cat." + category.name) : category.name;
    container.append(el("label", {}, box, el("span", { text })));
  }
}

const COMPARISON = ["shape", "codes", "columns", "knowledge", "left_out", "other"];

function renderComparison() {
  $("comparison").replaceChildren(...COMPARISON.map((row) => el("tr", {},
    el("th", { scope: "row", text: t(`cmp.${row}.label`) }),
    el("td", { text: t(`cmp.${row}.events`) }),
    el("td", { text: t(`cmp.${row}.tables`) }))));
}

function renderFormat() {
  for (const input of document.querySelectorAll('input[name="format"]')) input.checked = input.value === state.format;
  for (const input of document.querySelectorAll('input[name="who"]')) input.checked = input.value === state.who;
  $("events-box").hidden = state.format !== "events";
  $("tables-box").hidden = state.format !== "tables";
  $("cohort-box").hidden = state.who !== "cohort";
  for (const input of document.querySelectorAll('input[name="transfer"]')) input.checked = input.value === state.transfer;
  renderTableWarnings();
}

function cohortValue() {
  if (state.who === "all") return { value: null, valid: true };
  const manual = Boolean(state.cohorts && state.cohorts.error);
  const text = (manual ? $("cohort-manual") : $("cohort")).value.trim();
  if (!text) return { value: null, valid: false, missing: true };
  return /^\d{1,15}$/.test(text) ? { value: Number(text), valid: true } : { value: null, valid: false };
}

function renderTableWarnings() {
  const events = state.format === "events";
  const tables = events ? [] : selectedTables();
  const cohort = cohortValue();
  const messages = [];
  if (!cohort.valid && !cohort.missing) messages.push(t("warn.cohort_invalid"));
  const patientData = events || tables.some((table) => table.person);
  if (state.who === "all" && patientData) messages.push(t("warn.no_cohort"));
  if (events && state.include.has("note")) messages.push(t("warn.notes"));
  if (!events && state.selected.has("note")) messages.push(t("warn.notes"));
  const large = tables.filter((table) => LARGE_TABLES.has(table.name)).map((table) => table.name);
  if (large.length) messages.push(t("warn.large", { names: large.join(", ") }));
  const box = $("table-warning");
  box.replaceChildren(...messages.map((text) => el("p", { text })));
  box.hidden = messages.length === 0;
  const count = events ? state.include.size : tables.length;
  $("selected-count").textContent = cohort.missing ? t("warn.cohort_missing")
    : t(events ? "events.count" : "tables.count", { n: count });
  $("download").disabled = count === 0 || !cohort.valid || jobRunning();
  renderEstimate(events, tables, cohort);
}

/** How many people the download covers, and its likely size and time, from the last download. */
function renderEstimate(events, tables, cohort) {
  const box = $("estimate");
  let persons = null;
  if (state.who === "all") persons = state.sourcePersons;
  else if (cohort.valid && cohort.value != null && state.counted && Array.isArray(state.cohorts)) {
    const found = state.cohorts.find((c) => c.id === cohort.value);
    persons = found ? found.persons : null;
  }
  const patientData = events || tables.some((table) => table.person);
  box.hidden = persons == null || !patientData;
  if (box.hidden) return;
  const basis = state.basis[events ? "events" : "tables"];
  const n = number(persons);
  if (!basis || !basis.persons || !persons) {
    box.textContent = t(persons ? "estimate.first" : "estimate.people", { n });
    return;
  }
  const ratio = persons / basis.persons;
  box.textContent = t("estimate.full", {
    n, size: size(basis.bytes * ratio), time: duration(basis.seconds * ratio),
    date: new Date(basis.date).toLocaleDateString(state.lang),
  });
}

function duration(seconds) {
  if (seconds < 60) return t("estimate.minute");
  if (seconds < 5400) return t("estimate.minutes", { n: Math.round(seconds / 60) });
  return t("estimate.hours", { n: new Intl.NumberFormat(state.lang, { maximumFractionDigits: 1 }).format(seconds / 3600) });
}

async function startDownload() {
  showError($("tables-error"), null);
  const cohort = cohortValue();
  const categories = ((state.config && state.config.categories) || []).map((c) => c.name);
  const body = keyBody({
    source: state.source,
    format: state.format,
    include: categories.filter((name) => state.include.has(name)),
    tables: selectedTables().map((table) => table.name),
    cohort_id: cohort.value,
    readable: $("readable").checked,
    transfer: state.transfer,
  });
  $("download").disabled = true;
  let answer;
  try {
    answer = await api("POST", "api/jobs", body);
  } catch (error) {
    showError($("tables-error"), error);
    renderTableWarnings();
    return;
  }
  $("step-code").hidden = true;
  startPolling(answer.id);
  toParent({ type: "job-started", id: answer.id });
  $("step-progress").scrollIntoView({ behavior: "smooth", block: "start" });
}

// ---------------------------------------------------------------------------- step 4: progress

function jobRunning() {
  return Boolean(state.job && state.job.status === "running") || (state.jobId !== null && !state.job);
}

function startPolling(id) {
  state.jobId = id;
  state.job = null;
  state.events = [];
  $("job-log").replaceChildren();
  showError($("job-error"), null);
  $("step-progress").hidden = false;
  setControls();
  poll(0);
}

async function poll(failures) {
  const id = state.jobId;
  let snapshot;
  try {
    snapshot = await api("GET", `api/jobs/${id}?since=${state.events.length}`);
  } catch (error) {
    if (id !== state.jobId) return;
    showError($("job-error"), error);
    setTimeout(() => poll(failures + 1), Math.min(10000, 1000 * 2 ** failures));
    return;
  }
  if (id !== state.jobId) return;
  if (failures) showError($("job-error"), null);
  state.events.push(...snapshot.events);
  state.job = snapshot;
  renderJob();
  appendLog(snapshot.events);
  if (snapshot.status === "running") {
    setTimeout(() => poll(0), 800);
    return;
  }
  setControls();
  if (snapshot.status === "done") {
    if (state.source === snapshot.source) loadCohorts();  // the estimate learns from this download
    state.code = { path: snapshot.path, tables: snapshot.files, kind: snapshot.kind, size: snapshot.size };
    renderCode();
    $("step-code").hidden = false;
  }
  loadDownloads();
}

function setControls() {
  const running = jobRunning();
  $("cancel").hidden = !running;
  $("fetch-sources").disabled = running;
  document.querySelectorAll('#sources input').forEach((input) => (input.disabled = running));
  if (state.groups) renderTableWarnings();
}

function renderJob() {
  const job = state.job;
  if (!job) return;
  const card = $("step-progress");
  card.classList.toggle("failed", job.status === "failed");
  card.classList.toggle("succeeded", job.status === "done");
  if (job.status === "running") {
    $("job-status").textContent = job.progress === null ? t("status.preparing")
      : t("status.running", { percent: Math.floor(job.progress * 100) + " %" });
  } else {
    $("job-status").textContent = t("status." + job.status);
  }
  $("job-persons").textContent = job.persons !== null ? t("progress.persons", { n: number(job.persons) }) : "";
  const bar = $("job-bar");
  if (job.progress === null) bar.removeAttribute("value");
  else bar.value = job.progress;
  $("job-tables").replaceChildren(...job.tables.map((table) => el("tr", {},
    el("td", { text: table.name }),
    el("td", { text: number(table.rows) }),
    el("td", { class: "state-" + table.status, text: t("state." + table.status) }))));
  showError($("job-error"), job.error);
}

function eventText(event) {
  const p = { ...event.params };
  for (const name of ["count", "rows"]) if (typeof p[name] === "number") p[name] = number(p[name]);
  if (typeof p.bytes === "number") p.size = size(p.bytes);
  if (typeof p.seconds === "number") p.seconds = number(p.seconds);
  if (event.code === "start" && p.cohort != null) return t("ev.start_cohort", p);
  if (event.code === "error") {
    const message = I18N.en["err." + p.code] ? t("err." + p.code) : t("err.unknown");
    return t("ev.error", { message }) + (p.detail ? ` (${p.detail})` : "");
  }
  return t("ev." + event.code, p);
}

function appendLog(events) {
  const log = $("job-log");
  for (const event of events) {
    const time = new Date(event.time * 1000);
    const item = el("li", { class: event.level },
      el("time", { datetime: time.toISOString(), text: time.toLocaleTimeString(state.lang) }),
      el("span", { text: eventText(event) }));
    item.dataset.index = String(log.children.length);
    log.append(item);
  }
  log.scrollTop = log.scrollHeight;
}

function rerenderLog() {
  $("job-log").replaceChildren();
  appendLog(state.events);
}

async function cancelJob() {
  if (!state.jobId) return;
  $("cancel").disabled = true;
  try {
    await api("DELETE", `api/jobs/${state.jobId}`);
  } catch (error) {
    showError($("job-error"), error);
  } finally {
    $("cancel").disabled = false;
  }
}

// ---------------------------------------------------------------------------- step 5: code

// String literals: JSON escapes are valid in Python and R; Julia also interpolates "$".
const literal = {
  python: (s) => JSON.stringify(s),
  r: (s) => JSON.stringify(s),
  julia: (s) => JSON.stringify(s).replace(/\$/g, "\\$"),
};

/** A string literal of DuckDB SQL: quotes doubled. */
const sqlText = (s) => `'${s.replace(/'/g, "''")}'`;

/**
 * The code that reads a download, a few short lines with comments in the
 * page's language. On demand (lazy): Arrow in Python (as an Arrow table or a
 * pandas DataFrame) and in R (with dplyr), DuckDB in Julia; nothing is loaded until asked for, and only what is asked for.
 * Otherwise everything is loaded into data frames. The last line shows a
 * preview, so running the cell shows the data at once.
 */
function snippet(language, path, events, lazy) {
  const c = (key, params) => "# " + t("snip." + key, params);
  const file = path.replace(/\/$/, "") + "/events.parquet";
  const lines = lazy ? lazyLines(language, path, file, events, c) : eagerLines(language, path, file, events, c);
  return lines.join("\n");
}

function lazyLines(language, path, file, events, c) {
  const q = literal[language];
  if (events) {
    switch (language) {
      case "python":
        return ["import pandas as pd", "import pyarrow.dataset as ds", "",
          c("open_events"),
          `events = ds.dataset(${q(file)})`, "",
          c("then_two_labs"),
          c("as_arrow"),
          `#   labs = events.to_table(filter=ds.field("domain") == "measurement")`,
          c("as_pandas"),
          `#   labs = events.to_table(filter=ds.field("domain") == "measurement").to_pandas(types_mapper=pd.ArrowDtype)`, "",
          c("preview"),
          "events.head(10).to_pandas()"];
      case "r":
        return ["library(dplyr, warn.conflicts = FALSE)", "",
          c("open_events"),
          `events <- arrow::open_dataset(${q(file)})`, "",
          c("example_labs"),
          `# labs <- events |> filter(domain == "measurement") |> collect()`, "",
          c("preview"),
          "events |> head(10) |> collect()"];
      case "julia":
        return ["using DuckDB, DataFrames", "",
          c("open_events"),
          "db = DBInterface.connect(DuckDB.DB)",
          `DBInterface.execute(db, ${q(`CREATE VIEW events AS SELECT * FROM read_parquet(${sqlText(file)})`)})`, "",
          c("example_labs"),
          `# labs = DataFrame(DBInterface.execute(db, "SELECT * FROM events WHERE domain = 'measurement'"))`, "",
          c("preview"),
          `DataFrame(DBInterface.execute(db, "SELECT * FROM events LIMIT 10"))`];
    }
  }
  switch (language) {
    case "python":
      return ["import pathlib", "import pandas as pd", "import pyarrow.dataset as ds", "",
        c("open_tables"),
        `folder = pathlib.Path(${q(path)})`,
        `data = {f.stem: ds.dataset(f) for f in sorted(folder.glob("*.parquet"))}`, "",
        c("then_two_person"),
        c("as_arrow"),
        `#   person = data["person"].to_table(columns=["person_id", "year_of_birth"])`,
        c("as_pandas"),
        `#   person = data["person"].to_table(columns=["person_id", "year_of_birth"]).to_pandas(types_mapper=pd.ArrowDtype)`, "",
        c("names"),
        "list(data)"];
    case "r":
      return ["library(dplyr, warn.conflicts = FALSE)", "",
        c("open_tables"),
        `files <- list.files(${q(path)}, "\\\\.parquet$", full.names = TRUE)`,
        `data <- setNames(lapply(files, arrow::open_dataset), sub("\\\\.parquet$", "", basename(files)))`, "",
        c("example_person"),
        "# person <- collect(data$person)", "",
        c("names"),
        "names(data)"];
    case "julia":
      return ["using DuckDB, DataFrames", "",
        c("open_tables_julia"),
        "db = DBInterface.connect(DuckDB.DB)",
        `for file in filter(endswith(".parquet"), readdir(${q(path)}; join=true))`,
        `    table = splitext(basename(file))[1]`,
        `    DBInterface.execute(db, "CREATE VIEW \\"$table\\" AS SELECT * FROM read_parquet('$(replace(file, "'" => "''"))')")`,
        "end", "",
        c("example_person"),
        `# person = DataFrame(DBInterface.execute(db, "SELECT * FROM person"))`, "",
        c("names"),
        `DataFrame(DBInterface.execute(db, "SHOW TABLES"))`];
  }
  return [];
}

function eagerLines(language, path, file, events, c) {
  const q = literal[language];
  if (events) {
    switch (language) {
      case "python":
        return ["import pandas as pd", "", c("load_events"), `events = pd.read_parquet(${q(file)})`, "events"];
      case "r":
        return [c("load_events"), `events <- arrow::read_parquet(${q(file)})`, "head(events, 10)"];
      case "julia":
        return ["using Parquet2, DataFrames", "", c("load_events"),
          `events = DataFrame(Parquet2.Dataset(${q(file)}); copycols=false)`, "first(events, 10)"];
    }
  }
  switch (language) {
    case "python":
      return ["import pathlib", "import pandas as pd", "", c("load_tables"),
        `folder = pathlib.Path(${q(path)})`,
        `data = {f.stem: pd.read_parquet(f) for f in sorted(folder.glob("*.parquet"))}`, "", c("names"), "list(data)"];
    case "r":
      return [c("load_tables"),
        `files <- list.files(${q(path)}, "\\\\.parquet$", full.names = TRUE)`,
        `data <- setNames(lapply(files, arrow::read_parquet), sub("\\\\.parquet$", "", basename(files)))`, "", c("names"), "names(data)"];
    case "julia":
      return ["using Parquet2, DataFrames", "", c("load_tables"),
        `data = Dict(`,
        `    splitext(basename(file))[1] => DataFrame(Parquet2.Dataset(file); copycols=false)`,
        `    for file in filter(endswith(".parquet"), readdir(${q(path)}; join=true))`,
        `)`, "", c("names"), "collect(keys(data))"];
  }
  return [];
}

function renderCode() {
  if (!state.code) return;
  const { path, tables } = state.code;
  const events = state.code.kind === "events";
  const language = state.codeLang;
  for (const button of document.querySelectorAll("[data-code]")) {
    const selected = button.dataset.code === language;
    button.setAttribute("aria-selected", String(selected));
    button.tabIndex = selected ? 0 : -1;
  }
  $("code-panel").setAttribute("aria-labelledby", "tab-" + language);
  const lazy = state.read === "lazy";
  for (const input of document.querySelectorAll('input[name="read"]')) input.checked = input.value === state.read;
  $("read-why").textContent = t("read.why", { size: state.code.size != null ? size(state.code.size) : "?" });
  const lz = lazy ? "_lazy" : "";
  $("code-intro").textContent = events ? t(`code.intro${lz}_events`) : t(`code.intro${lz}`, { tables: tables.join(", ") });
  $("code-lang").textContent = t("code.label", { lang: LANGUAGES[language] });
  $("code").textContent = snippet(language, path, events, lazy);
  $("code-needs").textContent = t((lazy ? "code.needs.lazy." : "code.needs.") + language);
  $("code-use").textContent = events ? t(`code.use${lz}_events.${language}`)
    : tables.length ? t(`code.use${lz}.${language}`, { table: tables[0] }) : "";
  $("code-path").textContent = path;
  const days = state.config && state.config.keep_days;
  $("code-private").textContent = days ? t("code.private_keep", { days }) : t("code.private");
  $("copy").textContent = t("code.copy");
  renderInsert();
}

/** In JupyterLab, with a notebook open: a button that puts the line into it. */
function renderInsert() {
  const button = $("insert");
  const note = $("insert-note");
  const notebook = EMBEDDED ? state.notebook : null;
  button.hidden = !notebook;
  note.hidden = true;
  if (!notebook) return;
  button.textContent = t("code.insert", { name: notebook.name });
  const language = notebook.language;
  let problem = null;
  if (language && !(language in LANGUAGES)) problem = t("code.insert_unsupported");
  else if (language && language !== state.codeLang) problem = t("code.insert_mismatch", { lang: LANGUAGES[language] });
  button.disabled = Boolean(problem);
  if (problem) {
    note.textContent = problem;
    note.hidden = false;
  }
}

function insertCode() {
  toParent({ type: "insert", code: $("code").textContent, language: state.codeLang });
}

function chooseReadMode(mode) {
  state.read = mode;
  localStorage.setItem("data-access-ui-read", mode);
  renderCode();
}

function chooseCodeLanguage(language) {
  state.codeLang = language;
  localStorage.setItem("data-access-ui-code", language);
  renderCode();
}

async function copyCode() {
  const text = $("code").textContent;
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    const area = el("textarea", { readonly: true });
    area.value = text;
    document.body.append(area);
    area.select();
    const ok = document.execCommand && document.execCommand("copy");
    area.remove();
    if (!ok) {
      $("copy").textContent = t("code.copy_failed");
      return;
    }
  }
  $("copy").textContent = t("code.copied");
  setTimeout(() => ($("copy").textContent = t("code.copy")), 2000);
}

// ---------------------------------------------------------------------------- downloads

async function loadDownloads() {
  try {
    state.downloads = await api("GET", "api/downloads");
    showError($("downloads-error"), null);
  } catch (error) {
    showError($("downloads-error"), error);
  }
  renderDownloads();
}

function size(bytes) {
  const units = state.lang === "fr" ? ["o", "ko", "Mo", "Go"] : ["B", "KB", "MB", "GB"];
  let value = bytes;
  let unit = 0;
  while (value >= 1000 && unit < units.length - 1) {
    value /= 1000;
    unit += 1;
  }
  return `${new Intl.NumberFormat(state.lang, { maximumFractionDigits: 1 }).format(value)} ${units[unit]}`;
}

function renderDownloads() {
  const list = $("downloads");
  list.replaceChildren();
  $("downloads-empty").hidden = state.downloads.length > 0;
  const days = state.config && state.config.keep_days;
  $("downloads-keep").hidden = !days;
  if (days) $("downloads-keep").textContent = t("downloads.keep", { days });
  for (const download of state.downloads) {
    const created = download.created ? new Date(download.created).toLocaleString(state.lang) : "";
    const cohort = download.cohort_id == null ? null
      : (Array.isArray(state.cohorts) && state.cohorts.find((c) => c.id === download.cohort_id)) || { id: download.cohort_id };
    const expires = download.expires ? t("downloads.expires", { date: new Date(download.expires).toLocaleDateString(state.lang) }) : null;
    const meta = [created, download.source, cohort ? t("downloads.cohort", { id: cohortLabel(cohort) }) : null,
                  size(download.size), expires].filter(Boolean).join(" · ");
    list.append(el("li", {},
      el("div", {}, el("div", { class: "meta", text: meta }), el("div", { class: "names", text: download.tables.join(", ") })),
      el("div", { class: "buttons" },
        el("button", { type: "button", class: "secondary", text: t("downloads.show"), onclick: () => {
          state.code = { path: download.path, tables: download.tables, kind: download.kind, size: download.size };
          renderCode();
          $("step-code").hidden = false;
          $("step-code").scrollIntoView({ behavior: "smooth", block: "start" });
        } }),
        el("button", { type: "button", class: "danger", text: t("downloads.delete"), onclick: () => deleteDownload(download) }))));
  }
}

async function deleteDownload(download) {
  if (!confirm(t("downloads.delete_confirm", { tables: download.tables.join(", ") }))) return;
  try {
    await api("DELETE", `api/downloads/${encodeURIComponent(download.name)}`);
    if (state.code && state.code.path === download.path) {
      state.code = null;
      $("step-code").hidden = true;
    }
  } catch (error) {
    showError($("downloads-error"), error);
  }
  loadDownloads();
}

// ---------------------------------------------------------------------------- language

function applyLanguage() {
  document.documentElement.lang = state.lang;
  document.title = t("title");
  for (const node of document.querySelectorAll("[data-i18n]")) node.textContent = t(node.dataset.i18n);
  for (const button of document.querySelectorAll("[data-lang]")) {
    button.setAttribute("aria-pressed", String(button.dataset.lang === state.lang));
  }
  $("toggle-key").textContent = t($("api-key").type === "password" ? "key.show" : "key.hide");
  renderKeyNotice();
  renderCategories();
  renderComparison();
  renderCohorts();
  if (state.groups) renderTables();
  renderFormat();
  renderJob();
  rerenderLog();
  renderCode();
  renderDownloads();
  document.querySelectorAll(".error").forEach(renderError);
}

function setLanguage(lang) {
  state.lang = lang;
  localStorage.setItem("data-access-ui-lang", lang);
  applyLanguage();
}

// ---------------------------------------------------------------------------- wiring

function wire() {
  for (const button of document.querySelectorAll("[data-lang]")) {
    button.addEventListener("click", () => setLanguage(button.dataset.lang));
  }
  $("toggle-key").addEventListener("click", () => {
    const input = $("api-key");
    input.type = input.type === "password" ? "text" : "password";
    $("toggle-key").textContent = t(input.type === "password" ? "key.show" : "key.hide");
  });
  $("api-key").addEventListener("keydown", (event) => {
    if (event.key === "Enter") fetchSources();
  });
  $("fetch-sources").addEventListener("click", fetchSources);
  $("forget-key").addEventListener("click", forgetKey);
  $("cohort").addEventListener("change", () => {
    state.cohortChoice = $("cohort").value;
    renderTableWarnings();
  });
  $("cohort-manual").addEventListener("input", renderTableWarnings);
  for (const input of document.querySelectorAll('input[name="transfer"]')) {
    input.addEventListener("change", () => { state.transfer = input.value; });
  }
  for (const input of document.querySelectorAll('input[name="read"]')) {
    input.addEventListener("change", () => chooseReadMode(input.value));
  }
  for (const input of document.querySelectorAll('input[name="format"]')) {
    input.addEventListener("change", () => { state.format = input.value; renderFormat(); });
  }
  for (const input of document.querySelectorAll('input[name="who"]')) {
    input.addEventListener("change", () => {
      state.who = input.value;
      renderFormat();
      if (state.who === "cohort") $("cohort").focus();
    });
  }
  $("download").addEventListener("click", startDownload);
  $("cancel").addEventListener("click", cancelJob);
  $("copy").addEventListener("click", copyCode);
  $("insert").addEventListener("click", insertCode);
  if (EMBEDDED) {
    document.body.classList.add("embed");
    window.addEventListener("message", fromParent);
    // Keystrokes in this page do not reach JupyterLab: Escape closes the drawer from here.
    document.addEventListener("keydown", (event) => {
      if (event.key === "Escape" && !event.defaultPrevented) toParent({ type: "close" });
    });
  }
  const tabs = [...document.querySelectorAll("[data-code]")];
  for (const button of tabs) {
    button.addEventListener("click", () => chooseCodeLanguage(button.dataset.code));
    button.addEventListener("keydown", (event) => {
      const step = { ArrowRight: 1, ArrowLeft: -1 }[event.key];
      if (!step) return;
      const next = tabs[(tabs.indexOf(button) + step + tabs.length) % tabs.length];
      chooseCodeLanguage(next.dataset.code);
      next.focus();
    });
  }
}

wire();
applyLanguage();
loadState();
loadDownloads();
toParent({ type: "ready" });
