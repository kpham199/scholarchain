package scholarchain.core

import scala.collection.mutable.ListBuffer

/** Layer a configuration value came from, lowest precedence first. */
enum ConfigLayer:
  case Defaults, EnvironmentFile, EnvVars, Overrides

/** One known setting: dotted key, environment variable name, and a description. */
final case class ConfigKey(name: String, envVar: String, doc: String)

/** The complete, closed list of settings. Unknown keys in any layer are rejected (fail closed).
  *
  * Environment variables (all prefixed `SCHOLARCHAIN_`; a blank value counts as unset):
  *   - `SCHOLARCHAIN_CONFIG_FILE`: path of the environment-specific JSON file (read by
  *     [[ConfigLoader.fromSystem]] only; not a setting)
  *   - `SCHOLARCHAIN_AWS_REGION`, `SCHOLARCHAIN_AWS_ACCOUNT_ID` (optional, 12 digits)
  *   - `SCHOLARCHAIN_DATA_BUCKET`, `SCHOLARCHAIN_VECTOR_BUCKET`, `SCHOLARCHAIN_VECTOR_INDEX`,
  *     `SCHOLARCHAIN_NEPTUNE_ENDPOINT`, `SCHOLARCHAIN_DYNAMO_TABLE_PREFIX`
  *   - `SCHOLARCHAIN_EMBEDDING_MODEL_ID`, `SCHOLARCHAIN_EMBEDDING_DIMENSIONS`,
  *     `SCHOLARCHAIN_GENERATION_MODEL_ID`
  *   - `SCHOLARCHAIN_LLM_SECRET_NAME`: NAME of the AWS Secrets Manager secret, never its value
  *   - `SCHOLARCHAIN_GRAPH_WINDOW_START`, `SCHOLARCHAIN_GRAPH_WINDOW_END`,
  *     `SCHOLARCHAIN_GRAPH_POLICY_VERSION`
  *   - `SCHOLARCHAIN_MATCH_AUTO_ACCEPT`, `SCHOLARCHAIN_MATCH_REVIEW`,
  *     `SCHOLARCHAIN_MATCH_POLICY_VERSION`
  *   - Entity resolution (see [[ErSettings]], loaded by [[ConfigLoader.entityResolution]]):
  *     `SCHOLARCHAIN_MATCH_WEIGHT_NAME_SIMILARITY`, `SCHOLARCHAIN_MATCH_WEIGHT_FULL_NAME_EQUAL`,
  *     `SCHOLARCHAIN_MATCH_WEIGHT_SHARED_COAUTHORS`, `SCHOLARCHAIN_MATCH_WEIGHT_COAUTHOR_JACCARD`,
  *     `SCHOLARCHAIN_MATCH_WEIGHT_TITLE_JACCARD`, `SCHOLARCHAIN_MATCH_WEIGHT_YEAR_PROXIMITY`,
  *     `SCHOLARCHAIN_MATCH_WEIGHT_SAME_VENUE`, `SCHOLARCHAIN_MATCH_WEIGHT_AFFILIATION_JACCARD`,
  *     `SCHOLARCHAIN_MATCH_SHARED_COAUTHOR_SATURATION`, `SCHOLARCHAIN_MATCH_YEAR_DECAY_YEARS`,
  *     `SCHOLARCHAIN_MATCH_WORK_AUTO_ACCEPT`, `SCHOLARCHAIN_MATCH_WORK_REVIEW`,
  *     `SCHOLARCHAIN_MATCH_WORK_WEIGHT_TITLE`, `SCHOLARCHAIN_MATCH_WORK_WEIGHT_YEAR`,
  *     `SCHOLARCHAIN_MATCH_WORK_WEIGHT_FIRST_AUTHOR`,
  *     `SCHOLARCHAIN_MATCH_WORK_WEIGHT_AUTHOR_OVERLAP`,
  *     `SCHOLARCHAIN_MATCH_WORK_MAX_DOI_YEAR_DELTA`, `SCHOLARCHAIN_MATCH_ADJUDICATION_ENABLED`,
  *     `SCHOLARCHAIN_MATCH_ADJUDICATION_BAND_LOW`, `SCHOLARCHAIN_MATCH_ADJUDICATION_BAND_HIGH`,
  *     `SCHOLARCHAIN_MATCH_ADJUDICATION_MAX_PER_RUN`,
  *     `SCHOLARCHAIN_MATCH_ADJUDICATION_PROMPT_VERSION`,
  *     `SCHOLARCHAIN_MATCH_ADJUDICATION_MODEL_VERSION`
  *   - `SCHOLARCHAIN_BRIDGE_MAX_HOPS`, `SCHOLARCHAIN_BRIDGE_MIN_SCORE`,
  *     `SCHOLARCHAIN_BRIDGE_POLICY_VERSION`
  *   - Hadoop pipeline (see [[HadoopSettings]]): `SCHOLARCHAIN_HADOOP_BLOCK_MAX_SIZE`,
  *     `SCHOLARCHAIN_HADOOP_BLOCK_MAX_KEYS`, `SCHOLARCHAIN_HADOOP_TEAM_MAX_SIZE`,
  *     `SCHOLARCHAIN_HADOOP_MAX_RECORD_BYTES`, `SCHOLARCHAIN_HADOOP_REJECT_EXCERPT`,
  *     `SCHOLARCHAIN_HADOOP_PARTITIONS`, `SCHOLARCHAIN_HADOOP_POLICY_VERSION`
  *   - Storage loaders (see [[StorageSettings]], loaded by [[ConfigLoader.storage]]):
  *     `SCHOLARCHAIN_S3_PREFIX_RAW`, `SCHOLARCHAIN_S3_PREFIX_CURATED`,
  *     `SCHOLARCHAIN_S3_PREFIX_GRAPH`, `SCHOLARCHAIN_S3_PREFIX_SEMANTIC_CONTEXT`,
  *     `SCHOLARCHAIN_S3_PREFIX_REPORTS`, `SCHOLARCHAIN_S3_PREFIX_LOGS`,
  *     `SCHOLARCHAIN_S3_PREFIX_BULK_LOAD_STAGING`, `SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT`,
  *     `SCHOLARCHAIN_NEPTUNE_PORT`, `SCHOLARCHAIN_NEPTUNE_LOADER_ROLE_ARN`,
  *     `SCHOLARCHAIN_NEPTUNE_QUERY_TIMEOUT_MS`, `SCHOLARCHAIN_NEPTUNE_RESULT_ROW_LIMIT`,
  *     `SCHOLARCHAIN_DYNAMO_TABLE_RUN_LEDGER`, `SCHOLARCHAIN_DYNAMO_TABLE_ENTITY_LINK_CACHE`,
  *     `SCHOLARCHAIN_DYNAMO_TABLE_QUERY_SESSION`, `SCHOLARCHAIN_DYNAMO_TABLE_EVIDENCE_BUNDLE`,
  *     `SCHOLARCHAIN_DYNAMO_TABLE_ARTIFACT_REGISTRY`,
  *     `SCHOLARCHAIN_DYNAMO_TTL_QUERY_SESSION_SECONDS`,
  *     `SCHOLARCHAIN_VECTOR_INDEX_RESEARCHER_PROFILE`,
  *     `SCHOLARCHAIN_VECTOR_INDEX_COLLABORATION_COMMUNITY`,
  *     `SCHOLARCHAIN_VECTOR_INDEX_PAPER_ABSTRACT`, `SCHOLARCHAIN_VECTOR_INDEX_COLLABORATION_PATH`,
  *     `SCHOLARCHAIN_VECTOR_INDEX_TOPIC_INSTITUTION_SUMMARY`,
  *     `SCHOLARCHAIN_VECTOR_WRITE_BATCH_SIZE`, `SCHOLARCHAIN_STORAGE_RETRY_MAX_ATTEMPTS`,
  *     `SCHOLARCHAIN_STORAGE_RETRY_BASE_BACKOFF_MS`
  *   - External model clients (see [[ModelClientSettings]], loaded by
  *     [[ConfigLoader.modelClients]]): `SCHOLARCHAIN_EMBEDDING_PROVIDER`,
  *     `SCHOLARCHAIN_GENERATION_PROVIDER`, `SCHOLARCHAIN_EMBEDDING_ENDPOINT`,
  *     `SCHOLARCHAIN_GENERATION_ENDPOINT`, `SCHOLARCHAIN_EMBEDDING_API_KEY_ENV_VAR`,
  *     `SCHOLARCHAIN_GENERATION_API_KEY_ENV_VAR` (both hold an env var NAME, never a key),
  *     `SCHOLARCHAIN_MODEL_REQUEST_TIMEOUT_MS`, `SCHOLARCHAIN_MODEL_MAX_RETRIES`
  *   - Spend caps (see [[SpendCaps]], loaded by [[ConfigLoader.spendCaps]]):
  *     `SCHOLARCHAIN_LIMIT_MAX_MODEL_CALLS`, `SCHOLARCHAIN_LIMIT_MAX_INPUT_TOKENS`,
  *     `SCHOLARCHAIN_LIMIT_MAX_OUTPUT_TOKENS`, `SCHOLARCHAIN_LIMIT_MAX_EMBED_TOKENS`
  *   - Audit table (see [[AuditTableSettings]], loaded by [[ConfigLoader.auditTable]]):
  *     `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT`, `SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS`
  */
object ConfigKeys:
  val ConfigFileEnvVar = "SCHOLARCHAIN_CONFIG_FILE"

  /** Version of the config file format and of this key set. */
  val ContractVersion = 1

  private def k(n: String, e: String, d: String) = ConfigKey(n, "SCHOLARCHAIN_" + e, d)

  val all: List[ConfigKey] = List(
    k("aws.region", "AWS_REGION", "AWS region"),
    k("aws.accountId", "AWS_ACCOUNT_ID", "AWS account ID (optional)"),
    k("storage.dataBucket", "DATA_BUCKET", "S3 data bucket name"),
    k("storage.vectorBucket", "VECTOR_BUCKET", "S3 Vectors bucket name"),
    k("storage.vectorIndex", "VECTOR_INDEX", "S3 Vectors index name"),
    k("storage.neptuneEndpoint", "NEPTUNE_ENDPOINT", "Neptune endpoint host"),
    k("storage.dynamoTablePrefix", "DYNAMO_TABLE_PREFIX", "DynamoDB table name prefix"),
    k("models.embeddingModelId", "EMBEDDING_MODEL_ID", "embedding model ID"),
    k("models.embeddingDimensions", "EMBEDDING_DIMENSIONS", "embedding vector size"),
    k("models.generationModelId", "GENERATION_MODEL_ID", "answer generation model ID"),
    k("secrets.llmSecretName", "LLM_SECRET_NAME", "Secrets Manager secret NAME (optional)"),
    k("graph.windowStartYear", "GRAPH_WINDOW_START", "graph window start year"),
    k("graph.windowEndYear", "GRAPH_WINDOW_END", "graph window end year"),
    k("graph.policyVersion", "GRAPH_POLICY_VERSION", "graph policy version label"),
    k("match.autoAcceptThreshold", "MATCH_AUTO_ACCEPT", "auto-accept confidence threshold"),
    k("match.reviewThreshold", "MATCH_REVIEW", "send-to-review confidence threshold"),
    k("match.policyVersion", "MATCH_POLICY_VERSION", "matching policy version label"),
    // Entity resolution keys (Phase 5). Values below are PROVISIONAL proposals: first-principles
    // judgments, no gold labels exist yet. The human approves them at the phase gate. They are
    // deliberately NOT code defaults: every numeric and boolean value must come from a config
    // layer. Only the label match.adjudication.promptVersion (adj-prompt-v1) is shipped in
    // scholarchain-defaults.json. Existing keys keep their proposals: autoAcceptThreshold 0.85,
    // reviewThreshold 0.55.
    //  - weight.nameSimilarity 0.30: necessary but weak evidence for common names.
    //  - weight.fullNameEqual 0.10.
    //  - weight.sharedCoauthors 0.20: the strongest non-ID evidence.
    //  - weight.coauthorJaccard 0.10; weight.titleTokenJaccard 0.05; weight.yearProximity 0.05.
    //  - weight.sameVenue 0.10: applicable only when both venue ids share a namespace.
    //  - weight.affiliationJaccard 0.10: used only when both sides have affiliations; renormalised
    //    away otherwise.
    //  - sharedCoauthorSaturation 3 (integer >= 1): shared coauthors beyond this add no score.
    //  - yearDecayYears 10 (integer >= 1): year proximity decays to zero over this many years.
    k("match.weight.nameSimilarity", "MATCH_WEIGHT_NAME_SIMILARITY", "name similarity weight"),
    k("match.weight.fullNameEqual", "MATCH_WEIGHT_FULL_NAME_EQUAL", "full name equality weight"),
    k("match.weight.sharedCoauthors", "MATCH_WEIGHT_SHARED_COAUTHORS", "shared coauthors weight"),
    k("match.weight.coauthorJaccard", "MATCH_WEIGHT_COAUTHOR_JACCARD", "coauthor Jaccard weight"),
    k("match.weight.titleTokenJaccard", "MATCH_WEIGHT_TITLE_JACCARD", "title token Jaccard weight"),
    k("match.weight.yearProximity", "MATCH_WEIGHT_YEAR_PROXIMITY", "year proximity weight"),
    k("match.weight.sameVenue", "MATCH_WEIGHT_SAME_VENUE", "same venue weight"),
    k(
      "match.weight.affiliationJaccard",
      "MATCH_WEIGHT_AFFILIATION_JACCARD",
      "affiliation Jaccard weight"
    ),
    k(
      "match.sharedCoauthorSaturation",
      "MATCH_SHARED_COAUTHOR_SATURATION",
      "shared coauthor count at which the score saturates"
    ),
    k("match.yearDecayYears", "MATCH_YEAR_DECAY_YEARS", "years over which year proximity decays"),
    //  - work.autoAcceptThreshold 0.90, work.reviewThreshold 0.60.
    //  - work.weight.title 0.45, year 0.15, firstAuthor 0.20, authorOverlap 0.20.
    //  - work.maxDoiGroupYearDelta 1 (integer >= 0): max year difference inside one DOI group
    //    before it is reported as a conflict.
    k("match.work.autoAcceptThreshold", "MATCH_WORK_AUTO_ACCEPT", "work auto-accept threshold"),
    k("match.work.reviewThreshold", "MATCH_WORK_REVIEW", "work send-to-review threshold"),
    k("match.work.weight.title", "MATCH_WORK_WEIGHT_TITLE", "work title weight"),
    k("match.work.weight.year", "MATCH_WORK_WEIGHT_YEAR", "work year weight"),
    k(
      "match.work.weight.firstAuthor",
      "MATCH_WORK_WEIGHT_FIRST_AUTHOR",
      "work first author weight"
    ),
    k(
      "match.work.weight.authorOverlap",
      "MATCH_WORK_WEIGHT_AUTHOR_OVERLAP",
      "work author overlap weight"
    ),
    k(
      "match.work.maxDoiGroupYearDelta",
      "MATCH_WORK_MAX_DOI_YEAR_DELTA",
      "max year delta inside one DOI group"
    ),
    //  - adjudication.enabled false (boolean): adjudication is off unless switched on.
    //  - adjudication.bandLow 0.60, bandHigh 0.85: only scores in [bandLow, bandHigh] are
    //    adjudicable; reviewThreshold <= bandLow <= bandHigh <= autoAcceptThreshold.
    //  - adjudication.maxPerRun 100 (integer >= 0): cost bound per run.
    //  - adjudication.promptVersion adj-prompt-v1 (label, shipped default).
    //  - adjudication.modelVersion (required label, no shipped default): the approved value is
    //    "none, fake adjudicator only". It contains a comma and spaces on purpose; the loader
    //    accepts any non-blank text of at most 128 chars for this key (not a token).
    k("match.adjudication.enabled", "MATCH_ADJUDICATION_ENABLED", "adjudication switch (boolean)"),
    k("match.adjudication.bandLow", "MATCH_ADJUDICATION_BAND_LOW", "adjudication band low score"),
    k(
      "match.adjudication.bandHigh",
      "MATCH_ADJUDICATION_BAND_HIGH",
      "adjudication band high score"
    ),
    k(
      "match.adjudication.maxPerRun",
      "MATCH_ADJUDICATION_MAX_PER_RUN",
      "max adjudications per run"
    ),
    k(
      "match.adjudication.promptVersion",
      "MATCH_ADJUDICATION_PROMPT_VERSION",
      "adjudication prompt version label"
    ),
    k(
      "match.adjudication.modelVersion",
      "MATCH_ADJUDICATION_MODEL_VERSION",
      "adjudication model version label (required)"
    ),
    k("bridge.maxHops", "BRIDGE_MAX_HOPS", "bridge algorithm max hops"),
    k("bridge.minScore", "BRIDGE_MIN_SCORE", "bridge algorithm minimum score"),
    k("bridge.policyVersion", "BRIDGE_POLICY_VERSION", "bridge policy version label"),
    // Hadoop keys. Values below are PROVISIONAL proposals (the human approves them at the phase
    // gate). They are deliberately NOT code defaults: required values must come from a config
    // layer. Only hadoop.policyVersion (a label) is shipped in scholarchain-defaults.json.
    //  - maxBlockSize 200: a reducer buffers <= 200 mentions per block and emits at most
    //    200*199/2 = 19,900 pairs; larger blocks are skipped, counted and reported.
    //  - maxKeysPerMention 32: bounds map-side fan-out per mention.
    //  - team.maxSize 100: 100 authors = 4,950 pairs (500 would be 124,750); above it the team and
    //    author-paper records are emitted but no pairs.
    //  - maxRecordBytes 1048576 (1 MiB): hard bound for the record reader.
    //  - maxExcerptChars 512: reject excerpt bound (<= RejectRecord.MaxExcerptCharsCeiling).
    //  - partitions 4: reduce task count for local runs.
    k("hadoop.blocking.maxBlockSize", "HADOOP_BLOCK_MAX_SIZE", "max mentions buffered per block"),
    k(
      "hadoop.blocking.maxKeysPerMention",
      "HADOOP_BLOCK_MAX_KEYS",
      "max blocking keys per mention"
    ),
    k("hadoop.team.maxSize", "HADOOP_TEAM_MAX_SIZE", "max team size for which pairs are emitted"),
    k("hadoop.input.maxRecordBytes", "HADOOP_MAX_RECORD_BYTES", "max bytes of one input record"),
    k("hadoop.reject.maxExcerptChars", "HADOOP_REJECT_EXCERPT", "max chars of a reject excerpt"),
    k("hadoop.partitions", "HADOOP_PARTITIONS", "number of reduce partitions"),
    k("hadoop.policyVersion", "HADOOP_POLICY_VERSION", "hadoop pipeline policy version label"),
    // Storage loader keys (Phase 7). Additive: no existing key changed. All are deployment values
    // and are required by ConfigLoader.storage only; no value is shipped in
    // scholarchain-defaults.json and none has a code default. Numeric values must come from a
    // config layer. The bucket itself is the existing storage.dataBucket; these are key prefixes
    // inside it. Prefixes end in "/", never start with "/", and must not overlap one another.
    k("storage.prefix.raw", "S3_PREFIX_RAW", "S3 key prefix for raw inputs"),
    k("storage.prefix.curated", "S3_PREFIX_CURATED", "S3 key prefix for curated tables"),
    k("storage.prefix.graph", "S3_PREFIX_GRAPH", "S3 key prefix for graph exports"),
    k(
      "storage.prefix.semanticContext",
      "S3_PREFIX_SEMANTIC_CONTEXT",
      "S3 key prefix for semantic-context documents"
    ),
    k("storage.prefix.reports", "S3_PREFIX_REPORTS", "S3 key prefix for run reports"),
    k("storage.prefix.logs", "S3_PREFIX_LOGS", "S3 key prefix for logs"),
    k(
      "storage.prefix.bulkLoadStaging",
      "S3_PREFIX_BULK_LOAD_STAGING",
      "S3 key prefix for Neptune bulk-load staging files"
    ),
    // Neptune: the existing storage.neptuneEndpoint is the writer (cluster) host without a port.
    // The reader endpoint is a separate host; both share storage.neptunePort (1..65535).
    k(
      "storage.neptuneReaderEndpoint",
      "NEPTUNE_READER_ENDPOINT",
      "Neptune reader endpoint host (no scheme, no port)"
    ),
    k("storage.neptunePort", "NEPTUNE_PORT", "Neptune port for writer and reader endpoints"),
    k(
      "storage.neptuneLoaderRoleArn",
      "NEPTUNE_LOADER_ROLE_ARN",
      "IAM role ARN that the Neptune bulk loader assumes"
    ),
    k(
      "storage.neptuneQueryTimeoutMs",
      "NEPTUNE_QUERY_TIMEOUT_MS",
      "Neptune read query timeout in milliseconds"
    ),
    k(
      "storage.neptuneResultRowLimit",
      "NEPTUNE_RESULT_ROW_LIMIT",
      "max rows returned by one Neptune read query"
    ),
    // DynamoDB: full table names (not suffixes of storage.dynamoTablePrefix).
    k("storage.table.runLedger", "DYNAMO_TABLE_RUN_LEDGER", "RunLedger table name"),
    k(
      "storage.table.entityLinkCache",
      "DYNAMO_TABLE_ENTITY_LINK_CACHE",
      "EntityLinkCache table name"
    ),
    k("storage.table.querySession", "DYNAMO_TABLE_QUERY_SESSION", "QuerySession table name"),
    k("storage.table.evidenceBundle", "DYNAMO_TABLE_EVIDENCE_BUNDLE", "EvidenceBundle table name"),
    k(
      "storage.table.artifactRegistry",
      "DYNAMO_TABLE_ARTIFACT_REGISTRY",
      "ArtifactRegistry table name"
    ),
    // QuerySession items are disposable runtime state, so they carry a TTL. EvidenceBundle has no
    // TTL key: bundles are cited by answers and are not disposable without a human decision.
    k(
      "storage.ttl.querySessionSeconds",
      "DYNAMO_TTL_QUERY_SESSION_SECONDS",
      "QuerySession item time to live in seconds"
    ),
    // Audit (Phase 13b): the table name is a deployment value, required and not shipped, like the
    // other table names. Audit entries carry a TTL; the default 2592000 (30 days) is shipped in
    // scholarchain-defaults.json. Read only by ConfigLoader.auditTable, so StorageSettings and
    // every existing storage configuration are unchanged.
    k("storage.table.audit", "DYNAMO_TABLE_AUDIT", "Audit table name"),
    k(
      "storage.ttl.auditSeconds",
      "DYNAMO_TTL_AUDIT_SECONDS",
      "Audit item time to live in seconds"
    ),
    // S3 Vectors: the bucket is the existing storage.vectorBucket. Proposed index names:
    // researcher-profile-v1, collaboration-community-v1, paper-abstract-v1,
    // collaboration-path-v1, topic-institution-summary-v1. They are deployment values, so they
    // are required here and are not shipped as defaults.
    k(
      "storage.vectorIndexes.researcherProfile",
      "VECTOR_INDEX_RESEARCHER_PROFILE",
      "S3 Vectors index for researcher profiles"
    ),
    k(
      "storage.vectorIndexes.collaborationCommunity",
      "VECTOR_INDEX_COLLABORATION_COMMUNITY",
      "S3 Vectors index for collaboration communities"
    ),
    k(
      "storage.vectorIndexes.paperAbstract",
      "VECTOR_INDEX_PAPER_ABSTRACT",
      "S3 Vectors index for paper abstracts"
    ),
    k(
      "storage.vectorIndexes.collaborationPath",
      "VECTOR_INDEX_COLLABORATION_PATH",
      "S3 Vectors index for collaboration paths"
    ),
    k(
      "storage.vectorIndexes.topicInstitutionSummary",
      "VECTOR_INDEX_TOPIC_INSTITUTION_SUMMARY",
      "S3 Vectors index for topic and institution summaries"
    ),
    k(
      "storage.vectorWriteBatchSize",
      "VECTOR_WRITE_BATCH_SIZE",
      "vectors written per S3 Vectors put call"
    ),
    k("storage.retry.maxAttempts", "STORAGE_RETRY_MAX_ATTEMPTS", "max attempts per store call"),
    k(
      "storage.retry.baseBackoffMs",
      "STORAGE_RETRY_BASE_BACKOFF_MS",
      "base retry backoff in milliseconds"
    ),
    // External model clients (Phase 13b). Additive: no existing key changed. Read only by
    // ConfigLoader.modelClients and ConfigLoader.spendCaps. The defaults below are human-approved
    // and are shipped in scholarchain-defaults.json (defaults layer), not as code defaults; any
    // higher layer replaces them key by key.
    //  - embeddingProvider: voyage | bedrock (default voyage). Unknown values are rejected.
    //  - generationProvider: anthropic | bedrock (default anthropic). Unknown values are rejected.
    //    Bedrock stays selectable, but its adapters fail closed (not implemented; quota denied).
    k("models.embeddingProvider", "EMBEDDING_PROVIDER", "embedding provider: voyage | bedrock"),
    k(
      "models.generationProvider",
      "GENERATION_PROVIDER",
      "generation provider: anthropic | bedrock"
    ),
    //  - embeddingEndpoint default https://api.voyageai.com/v1/embeddings (UNVERIFIED against
    //    Voyage AI's official docs in this session).
    //  - generationEndpoint default https://api.anthropic.com/v1/messages (UNVERIFIED against
    //    Anthropic's official docs in this session).
    //    Each is checked only against the provider actually selected (a bedrock selection does
    //    not require, use or validate its endpoint). The host is allowlisted per provider: voyage
    //    only api.voyageai.com, anthropic only api.anthropic.com (both host names UNVERIFIED
    //    against the vendors' official docs in this session), over https. The one exception is a
    //    loopback host (127.0.0.1, localhost, [::1]) over http or https, so tests can use local
    //    fakes. The port, if given, is in 1..65535. No user info, query or fragment is allowed
    //    (a URL must never carry a credential).
    k("models.embeddingEndpoint", "EMBEDDING_ENDPOINT", "embedding API endpoint URL"),
    k("models.generationEndpoint", "GENERATION_ENDPOINT", "generation API endpoint URL"),
    //  - embeddingApiKeyEnvVar default VOYAGE_API_KEY, generationApiKeyEnvVar default
    //    ANTHROPIC_API_KEY: the NAME of the environment variable that holds the API key, matching
    //    [A-Z][A-Z0-9_]{2,63} and not starting with AWS_ or SCHOLARCHAIN_ (so config can never
    //    point an adapter at AWS credentials or at another setting). The key VALUE is never a
    //    config key and is never read by core.
    k(
      "models.embeddingApiKeyEnvVar",
      "EMBEDDING_API_KEY_ENV_VAR",
      "NAME of the env var holding the embedding API key (never the key)"
    ),
    k(
      "models.generationApiKeyEnvVar",
      "GENERATION_API_KEY_ENV_VAR",
      "NAME of the env var holding the generation API key (never the key)"
    ),
    //  - requestTimeoutMs 30000 (integer in 1..600000); maxRetries 2 (integer in 0..5).
    k(
      "models.requestTimeoutMs",
      "MODEL_REQUEST_TIMEOUT_MS",
      "external model request timeout in milliseconds"
    ),
    k("models.maxRetries", "MODEL_MAX_RETRIES", "external model call retries (0..5)"),
    // Per-run spend caps (human-approved defaults; ceilings in SpendCaps are hard bounds):
    //  - maxModelCalls 300 (1..SpendCaps.MaxModelCallsCeiling)
    //  - maxInputTokens 1500000 (1..SpendCaps.MaxInputTokensCeiling)
    //  - maxOutputTokens 300000 (1..SpendCaps.MaxOutputTokensCeiling)
    //  - maxEmbedTokens 20000000 (1..SpendCaps.MaxEmbedTokensCeiling)
    k("limits.maxModelCalls", "LIMIT_MAX_MODEL_CALLS", "max generation model calls per run"),
    k("limits.maxInputTokens", "LIMIT_MAX_INPUT_TOKENS", "max generation input tokens per run"),
    k("limits.maxOutputTokens", "LIMIT_MAX_OUTPUT_TOKENS", "max generation output tokens per run"),
    k("limits.maxEmbedTokens", "LIMIT_MAX_EMBED_TOKENS", "max embedding input tokens per run")
  )
  val byName: Map[String, ConfigKey] = all.map(c => c.name -> c).toMap

/** Merged configuration plus the layer each value came from. */
final case class ResolvedConfig(values: Map[String, String], origins: Map[String, ConfigLayer])

/** Policy parameters: windows, thresholds, bridge algorithm. No deployment values. */
final case class PolicySettings(
    graphWindow: TimeWindow,
    graphPolicyVersion: String,
    matchAutoAcceptThreshold: Double,
    matchReviewThreshold: Double,
    matchPolicyVersion: String,
    bridgeMaxHops: Int,
    bridgeMinScore: Double,
    bridgePolicyVersion: String
)

/** Deployment values. Secrets are referenced by name only. */
final case class DeploymentSettings(
    awsRegion: String,
    awsAccountId: Option[String],
    dataBucket: String,
    vectorBucket: String,
    vectorIndex: String,
    neptuneEndpoint: String,
    dynamoTablePrefix: String,
    embeddingModelId: String,
    embeddingDimensions: Int,
    generationModelId: String,
    llmSecretName: Option[String]
)

/** Hadoop pipeline limits. All counts are positive. Proposed values and reasons are documented next
  * to the keys in [[ConfigKeys.all]]. Loaded with [[ConfigLoader.hadoop]]; not part of
  * [[Settings]].
  */
final case class HadoopSettings(
    blockMaxSize: Int,
    blockMaxKeysPerMention: Int,
    teamMaxSize: Int,
    maxRecordBytes: Int,
    rejectMaxExcerptChars: Int,
    partitions: Int,
    policyVersion: String
)

/** Weights of the researcher (mention pair) score. Each is finite and >= 0; the sum is > 0. */
final case class MentionWeights(
    nameSimilarity: Double,
    fullNameEqual: Double,
    sharedCoauthors: Double,
    coauthorJaccard: Double,
    titleTokenJaccard: Double,
    yearProximity: Double,
    sameVenue: Double,
    affiliationJaccard: Double
):
  def all: List[Double] = List(
    nameSimilarity,
    fullNameEqual,
    sharedCoauthors,
    coauthorJaccard,
    titleTokenJaccard,
    yearProximity,
    sameVenue,
    affiliationJaccard
  )

/** Work matching parameters. Weights are finite and >= 0 with a sum > 0. */
final case class WorkMatchSettings(
    autoAcceptThreshold: Double,
    reviewThreshold: Double,
    weightTitle: Double,
    weightYear: Double,
    weightFirstAuthor: Double,
    weightAuthorOverlap: Double,
    maxDoiGroupYearDelta: Int
)

/** Adjudication parameters. `modelVersion` is a free label (may contain spaces and commas). */
final case class AdjudicationSettings(
    enabled: Boolean,
    bandLow: Double,
    bandHigh: Double,
    maxPerRun: Int,
    promptVersion: String,
    modelVersion: String
)

/** Entity resolution settings: only the `match.*` keys. Loaded with
  * [[ConfigLoader.entityResolution]]; not part of [[Settings]] or [[PolicySettings]]. Proposed
  * values and reasons are documented next to the keys in [[ConfigKeys.all]].
  */
final case class ErSettings(
    autoAcceptThreshold: Double,
    reviewThreshold: Double,
    policyVersion: String,
    mention: MentionWeights,
    sharedCoauthorSaturation: Int,
    yearDecayYears: Int,
    work: WorkMatchSettings,
    adjudication: AdjudicationSettings
)

/** S3 layout: the data bucket and the key prefixes inside it. Every prefix ends in `/`. */
final case class S3Layout(
    dataBucket: String,
    rawPrefix: String,
    curatedPrefix: String,
    graphPrefix: String,
    semanticContextPrefix: String,
    reportsPrefix: String,
    logsPrefix: String,
    bulkLoadStagingPrefix: String
)

/** Neptune endpoints (hosts without scheme or port), the shared port, the bulk-loader role and the
  * read query bounds.
  */
final case class NeptuneSettings(
    writerEndpoint: String,
    readerEndpoint: String,
    port: Int,
    loaderRoleArn: String,
    queryTimeoutMs: Int,
    resultRowLimit: Int
)

/** Full DynamoDB table names, plus the QuerySession item TTL. */
final case class DynamoTables(
    runLedger: String,
    entityLinkCache: String,
    querySession: String,
    evidenceBundle: String,
    artifactRegistry: String,
    querySessionTtlSeconds: Int
)

/** The Audit DynamoDB table name and its item TTL. Loaded with [[ConfigLoader.auditTable]]; not
  * part of [[DynamoTables]], so the arity of [[StorageSettings]] is unchanged.
  */
final case class AuditTableSettings(tableName: String, ttlSeconds: Int)
object AuditTableSettings:
  /** The shipped default of `storage.ttl.auditSeconds`: 30 days. */
  val DefaultTtlSeconds: Int = 2592000

/** The five S3 Vectors index names. */
final case class VectorIndexes(
    researcherProfile: String,
    collaborationCommunity: String,
    paperAbstract: String,
    collaborationPath: String,
    topicInstitutionSummary: String
):
  def all: List[String] = List(
    researcherProfile,
    collaborationCommunity,
    paperAbstract,
    collaborationPath,
    topicInstitutionSummary
  )

/** S3 Vectors bucket, indexes and write sizing. `embeddingModelId` and `embeddingDimensions` are
  * the existing `models.*` keys, repeated here so loaders need no other reader.
  */
final case class VectorSettings(
    bucket: String,
    indexes: VectorIndexes,
    embeddingModelId: String,
    embeddingDimensions: Int,
    writeBatchSize: Int
)

/** Retry policy for store calls. Both values are >= 1. */
final case class RetrySettings(maxAttempts: Int, baseBackoffMs: Int)

/** Everything the storage loaders need. Loaded with [[ConfigLoader.storage]]; not part of
  * [[Settings]], so configurations without the storage keys still load for every other reader.
  */
final case class StorageSettings(
    awsRegion: String,
    awsAccountId: Option[String],
    s3: S3Layout,
    neptune: NeptuneSettings,
    dynamo: DynamoTables,
    vectors: VectorSettings,
    retry: RetrySettings
)

/** External embedding provider. Wire names are the `models.embeddingProvider` config values. */
enum EmbeddingProvider(val wire: String):
  case Voyage  extends EmbeddingProvider("voyage")
  case Bedrock extends EmbeddingProvider("bedrock")
object EmbeddingProvider:
  def fromWire(s: String): Option[EmbeddingProvider] = values.find(_.wire == s)

/** External generation provider. Wire names are the `models.generationProvider` config values. */
enum GenerationProvider(val wire: String):
  case Anthropic extends GenerationProvider("anthropic")
  case Bedrock   extends GenerationProvider("bedrock")
object GenerationProvider:
  def fromWire(s: String): Option[GenerationProvider] = values.find(_.wire == s)

/** Per-run spend caps for external model calls. Every value is >= 1 and <= its ceiling. Loaded with
  * [[ConfigLoader.spendCaps]].
  */
final case class SpendCaps(
    maxModelCalls: Int,
    maxInputTokens: Long,
    maxOutputTokens: Long,
    maxEmbedTokens: Long
)
object SpendCaps:
  /** Hard upper bounds, human-approved in Phase 13b (2026-11-27): 2x the approved default for model
    * calls, input tokens and output tokens, and 2.5x for embedding tokens. A configured cap above
    * its ceiling is rejected, never clamped.
    *
    * The caps are counted per process: separate processes (or restarts) each get their own budget,
    * so these are not a global spend limit. The spend limit configured with each provider is the
    * true hard cap.
    */
  val MaxModelCallsCeiling: Int    = 600
  val MaxInputTokensCeiling: Long  = 3000000L
  val MaxOutputTokensCeiling: Long = 600000L
  val MaxEmbedTokensCeiling: Long  = 50000000L

/** Everything an external model client (embedding or generation adapter) needs. Loaded with
  * [[ConfigLoader.modelClients]]; not part of [[Settings]], [[DeploymentSettings]] or
  * [[StorageSettings]], so their arities are unchanged.
  *
  * The `*ApiKeyEnvVar` fields hold the NAME of an environment variable. The API key VALUE is never
  * a config key, is never read by core, and therefore never appears in this class's `toString` or
  * in any validation error. Adapters read the named variable themselves at call time.
  *
  * `embeddingModelId`, `embeddingDimensions` and `generationModelId` are the existing `models.*`
  * keys (required, no shipped default), repeated here so adapters need no other reader.
  * `embeddingDimensions` is deliberately not defaulted (it must match the vector index dimension, a
  * deployment value); 1024 for voyage-4-lite is UNVERIFIED, and adapters check vector length at
  * runtime.
  *
  * `embeddingEndpoint` is `Some` (a validated, allowlisted URI) only when the embedding provider is
  * voyage, and `generationEndpoint` only when the generation provider is anthropic; for bedrock
  * they are `None`, so adapters never re-parse or misuse an endpoint.
  */
final case class ModelClientSettings(
    embeddingProvider: EmbeddingProvider,
    generationProvider: GenerationProvider,
    embeddingModelId: String,
    embeddingDimensions: Int,
    generationModelId: String,
    embeddingEndpoint: Option[java.net.URI],
    generationEndpoint: Option[java.net.URI],
    embeddingApiKeyEnvVar: String,
    generationApiKeyEnvVar: String,
    requestTimeoutMs: Int,
    maxRetries: Int,
    caps: SpendCaps
)
object ModelClientSettings:
  /** Inclusive bound of `models.maxRetries`. */
  val MaxRetriesCeiling: Int = 5

  /** Inclusive bound of `models.requestTimeoutMs` (10 minutes). */
  val MaxRequestTimeoutMs: Int = 600000

  /** The only non-loopback endpoint host allowed for voyage (UNVERIFIED against Voyage AI docs). */
  val VoyageHost: String = "api.voyageai.com"

  /** The only non-loopback endpoint host allowed for anthropic (UNVERIFIED against Anthropic docs).
    */
  val AnthropicHost: String = "api.anthropic.com"

  /** API key env var names may not start with these prefixes. */
  val ForbiddenKeyVarPrefixes: List[String] = List("AWS_", "SCHOLARCHAIN_")

final case class Settings(policy: PolicySettings, deployment: DeploymentSettings)

/** Layered configuration loader.
  *
  * Precedence, lowest to highest: (1) defaults file (classpath resource
  * `scholarchain-defaults.json`: policy version labels, plus the human-approved external model
  * client and spend cap defaults read by [[ConfigLoader.modelClients]]; no deployment value), (2)
  * environment-specific file (path from `SCHOLARCHAIN_CONFIG_FILE`), (3) environment variables, (4)
  * explicit overrides. A higher layer replaces a lower one key by key.
  *
  * File format (JSON, versioned):
  * `{"configVersion": 1, "values": {"<key>": <string|number|bool>}}`. An unsupported
  * `configVersion`, an unknown key, a non-scalar value, or a value that looks like a credential
  * (AWS access key ID, PEM private key, or a `sk-ant-` or `pa-` prefixed API key token) is rejected
  * in every layer and every key, including model IDs and endpoint paths; the error never echoes the
  * value. Required settings have no code defaults; a missing required value is an error naming the
  * key and its environment variable.
  */
object ConfigLoader:
  private def err(path: String, code: ValidationCode, msg: String) =
    ValidationError(path, code, msg)

  /** Credential shapes: AWS access key IDs, PEM private keys, and API key tokens with the `sk-ant-`
    * (Anthropic) or `pa-` (Voyage AI) prefix followed by at least 16 token chars and not preceded
    * by a letter or digit. The two API key prefixes are UNVERIFIED against vendor docs.
    *
    * A `pa-` token must also contain an upper-case letter or an underscore. `pa-` is a common word
    * fragment, and a lower-case hyphenated label (letters, digits and `-` only, the repository's
    * naming style for indexes, prefixes and model IDs) can therefore never be rejected as a
    * credential, while a mixed-case random token still is. Assumption (UNVERIFIED against Voyage AI
    * docs): Voyage keys are mixed-case; an all-lower-case key would not be caught by this pattern.
    */
  private val Credential =
    ("""(AKIA|ASIA)[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----""" +
      """|(?<![A-Za-z0-9])(sk-ant-[A-Za-z0-9_-]{16,}""" +
      """|pa-(?=[A-Za-z0-9_-]*[A-Z_])[A-Za-z0-9_-]{16,})""").r

  private def checkValue(path: String, v: String): List[ValidationError] =
    if Credential.findFirstIn(v).isDefined then
      List(
        err(
          path,
          ValidationCode.InvalidValue,
          "value looks like a credential; reference secrets by name"
        )
      )
    else Nil

  /** Parse one config file into key to value. */
  def parseFile(json: String): Either[List[ValidationError], Map[String, String]] =
    try
      val root    = ujson.read(json).obj
      val version = root.get("configVersion").map(_.num.toInt)
      if !version.contains(ConfigKeys.ContractVersion) then
        Left(
          List(
            err(
              "configVersion",
              ValidationCode.UnsupportedConfigVersion,
              s"expected ${ConfigKeys.ContractVersion}, got ${version.getOrElse("none")}"
            )
          )
        )
      else
        val errs                                     = ListBuffer.empty[ValidationError]
        val out                                      = Map.newBuilder[String, String]
        val entries: Iterable[(String, ujson.Value)] =
          root.get("values").map(_.obj.toSeq).getOrElse(Seq.empty)
        entries.foreach { (key, v) =>
          if !ConfigKeys.byName.contains(key) then
            errs += err(key, ValidationCode.UnknownConfigKey, "unknown config key")
          else
            val s = v match
              case ujson.Str(x)  => Some(x)
              case ujson.Bool(b) => Some(b.toString)
              case ujson.Num(d)  =>
                Some(if d == d.toLong.toDouble then d.toLong.toString else d.toString)
              case _ => None
            s match
              case None =>
                errs += err(
                  key,
                  ValidationCode.InvalidValue,
                  "value must be string, number or boolean"
                )
              case Some(x) =>
                errs ++= checkValue(key, x)
                out += key -> x
        }
        if errs.isEmpty then Right(out.result()) else Left(errs.toList)
    catch
      case scala.util.control.NonFatal(t) =>
        Left(List(err("$", ValidationCode.MalformedWire, s"bad config file: ${t.getMessage}")))

  /** Pure merge of the four layers. */
  def resolve(
      defaultsJson: String,
      environmentFileJson: Option[String],
      env: Map[String, String],
      overrides: Map[String, String]
  ): Either[List[ValidationError], ResolvedConfig] =
    val errs                                                    = ListBuffer.empty[ValidationError]
    var values                                                  = Map.empty[String, String]
    var origins                                                 = Map.empty[String, ConfigLayer]
    def apply(layer: ConfigLayer, m: Map[String, String]): Unit =
      m.foreach { (k, v) =>
        values += k  -> v
        origins += k -> layer
      }
    parseFile(defaultsJson).fold(errs ++= _, apply(ConfigLayer.Defaults, _))
    environmentFileJson.foreach(j =>
      parseFile(j).fold(errs ++= _, apply(ConfigLayer.EnvironmentFile, _))
    )
    val fromEnv = ConfigKeys.all.flatMap { c =>
      env.get(c.envVar).filter(_.trim.nonEmpty).map { v =>
        errs ++= checkValue(c.envVar, v)
        c.name -> v.trim
      }
    }.toMap
    apply(ConfigLayer.EnvVars, fromEnv)
    overrides.foreach { (k, v) =>
      if !ConfigKeys.byName.contains(k) then
        errs += err(k, ValidationCode.UnknownConfigKey, "unknown override key")
      else
        errs ++= checkValue(k, v)
        apply(ConfigLayer.Overrides, Map(k -> v.trim))
    }
    if errs.isEmpty then Right(ResolvedConfig(values, origins)) else Left(errs.toList)

  /** Load from the classpath defaults, `SCHOLARCHAIN_CONFIG_FILE` and the process environment. */
  def fromSystem(
      overrides: Map[String, String] = Map.empty
  ): Either[List[ValidationError], ResolvedConfig] =
    import scala.jdk.CollectionConverters.*
    val in = ConfigLoader.getClass.getResourceAsStream("/scholarchain-defaults.json")
    if in == null then
      Left(
        List(
          err(
            "defaults",
            ValidationCode.MissingRequired,
            "scholarchain-defaults.json not on classpath"
          )
        )
      )
    else
      val defaults = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
      in.close()
      val env = System.getenv().asScala.toMap
      try
        val file = env
          .get(ConfigKeys.ConfigFileEnvVar)
          .filter(_.trim.nonEmpty)
          .map(p =>
            new String(
              java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(p)),
              java.nio.charset.StandardCharsets.UTF_8
            )
          )
        resolve(defaults, file, env, overrides)
      catch
        case scala.util.control.NonFatal(t) =>
          Left(
            List(
              err(
                ConfigKeys.ConfigFileEnvVar,
                ValidationCode.MalformedWire,
                s"cannot read config file: ${t.getMessage}"
              )
            )
          )

  private final class Extract(cfg: ResolvedConfig):
    val errors                           = ListBuffer.empty[ValidationError]
    def opt(key: String): Option[String] = cfg.values.get(key)
    def str(key: String): String         = cfg.values.get(key) match
      case Some(v) if v.trim.nonEmpty => v
      case _                          =>
        errors += err(
          key,
          ValidationCode.MissingRequired,
          s"required; set ${ConfigKeys.byName(key).envVar} or the file key"
        )
        ""
    private def present(key: String): Boolean = cfg.values.get(key).exists(_.trim.nonEmpty)
    def int(key: String): Int                 = str(key).toIntOption.getOrElse {
      if present(key) then errors += err(key, ValidationCode.InvalidValue, "not an integer")
      0
    }
    def lng(key: String): Long = str(key).toLongOption.getOrElse {
      if present(key) then errors += err(key, ValidationCode.InvalidValue, "not an integer")
      0L
    }
    def dbl(key: String): Double = str(key).toDoubleOption.getOrElse {
      if present(key) then errors += err(key, ValidationCode.InvalidValue, "not a number")
      Double.NaN
    }
    def bool(key: String): Boolean = str(key).trim.toLowerCase(java.util.Locale.ROOT) match
      case "true"  => true
      case "false" => false
      case _       =>
        if present(key) then errors += err(key, ValidationCode.InvalidValue, "not true or false")
        false

    /** [[str]] when `needed`; otherwise the key is not read and an empty string is returned. */
    def strIf(needed: Boolean, key: String): String = if needed then str(key) else ""

  def policy(cfg: ResolvedConfig): Either[List[ValidationError], PolicySettings] =
    val x = Extract(cfg)
    val p = PolicySettings(
      TimeWindow(x.int("graph.windowStartYear"), x.int("graph.windowEndYear")),
      x.str("graph.policyVersion"),
      x.dbl("match.autoAcceptThreshold"),
      x.dbl("match.reviewThreshold"),
      x.str("match.policyVersion"),
      x.int("bridge.maxHops"),
      x.dbl("bridge.minScore"),
      x.str("bridge.policyVersion")
    )
    if x.errors.isEmpty then
      val errs = Validation.timeWindow("graph.window", p.graphWindow) ++
        Validation.confidence("match.autoAcceptThreshold", p.matchAutoAcceptThreshold) ++
        Validation.confidence("match.reviewThreshold", p.matchReviewThreshold) ++
        (if p.matchReviewThreshold > p.matchAutoAcceptThreshold then
           List(
             err(
               "match.reviewThreshold",
               ValidationCode.InvalidValue,
               "must be <= autoAcceptThreshold"
             )
           )
         else Nil) ++
        (if p.bridgeMaxHops < 1 then
           List(err("bridge.maxHops", ValidationCode.InvalidValue, "must be >= 1"))
         else Nil) ++
        Validation.finite("bridge.minScore", p.bridgeMinScore)
      if errs.isEmpty then Right(p) else Left(errs)
    else Left(x.errors.toList)

  def deployment(cfg: ResolvedConfig): Either[List[ValidationError], DeploymentSettings] =
    val x = Extract(cfg)
    val d = DeploymentSettings(
      x.str("aws.region"),
      x.opt("aws.accountId"),
      x.str("storage.dataBucket"),
      x.str("storage.vectorBucket"),
      x.str("storage.vectorIndex"),
      x.str("storage.neptuneEndpoint"),
      x.str("storage.dynamoTablePrefix"),
      x.str("models.embeddingModelId"),
      x.int("models.embeddingDimensions"),
      x.str("models.generationModelId"),
      // A blank secret NAME (file or override) counts as unset, like a blank env var.
      x.opt("secrets.llmSecretName").filter(_.trim.nonEmpty)
    )
    if x.errors.isEmpty then
      val errs =
        (if d.awsRegion.matches("[a-z]{2}(-[a-z]+)+-[0-9]") then Nil
         else List(err("aws.region", ValidationCode.InvalidValue, "not an AWS region name"))) ++
          d.awsAccountId
            .filterNot(_.matches("[0-9]{12}"))
            .map(_ => err("aws.accountId", ValidationCode.InvalidValue, "must be 12 digits"))
            .toList ++
          (if d.embeddingDimensions > 0 then Nil
           else
             List(err("models.embeddingDimensions", ValidationCode.InvalidValue, "must be > 0"))) ++
          d.llmSecretName
            .filter(_.exists(Character.isWhitespace))
            .map(_ =>
              err(
                "secrets.llmSecretName",
                ValidationCode.InvalidValue,
                "secret name must not contain whitespace"
              )
            )
            .toList
      if errs.isEmpty then Right(d) else Left(errs)
    else Left(x.errors.toList)

  def hadoop(cfg: ResolvedConfig): Either[List[ValidationError], HadoopSettings] =
    val x = Extract(cfg)
    val h = HadoopSettings(
      x.int("hadoop.blocking.maxBlockSize"),
      x.int("hadoop.blocking.maxKeysPerMention"),
      x.int("hadoop.team.maxSize"),
      x.int("hadoop.input.maxRecordBytes"),
      x.int("hadoop.reject.maxExcerptChars"),
      x.int("hadoop.partitions"),
      x.str("hadoop.policyVersion")
    )
    if x.errors.isEmpty then
      def positive(key: String, v: Int) =
        if v >= 1 then Nil else List(err(key, ValidationCode.InvalidValue, "must be >= 1"))
      val errs = positive("hadoop.blocking.maxBlockSize", h.blockMaxSize) ++
        positive("hadoop.blocking.maxKeysPerMention", h.blockMaxKeysPerMention) ++
        positive("hadoop.team.maxSize", h.teamMaxSize) ++
        positive("hadoop.input.maxRecordBytes", h.maxRecordBytes) ++
        positive("hadoop.reject.maxExcerptChars", h.rejectMaxExcerptChars) ++
        positive("hadoop.partitions", h.partitions) ++
        (if h.rejectMaxExcerptChars > RejectRecord.MaxExcerptCharsCeiling then
           List(
             err(
               "hadoop.reject.maxExcerptChars",
               ValidationCode.InvalidValue,
               s"must be <= ${RejectRecord.MaxExcerptCharsCeiling}"
             )
           )
         else Nil)
      if errs.isEmpty then Right(h) else Left(errs)
    else Left(x.errors.toList)

  /** IAM role ARN in any partition: `arn:aws[-x]:iam::<12 digits>:role/<path and name>`. */
  private val RoleArn =
    """arn:aws(-[a-z]+)*:iam::([0-9]{12}):role/[A-Za-z0-9+=,.@_-]+(/[A-Za-z0-9+=,.@_-]+)*""".r

  /** DNS host name: dotted labels, no scheme, port, path or trailing dot. */
  private val HostName =
    """(?i)[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+""".r

  /** S3 general purpose and S3 Vectors bucket names: 3..63 chars of lower-case letters, digits,
    * dots and hyphens, starting and ending with a letter or digit, no `..`, not IP-shaped.
    */
  private def bucketErrors(key: String, b: String): List[ValidationError] =
    val shapeOk = b.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]") && !b.contains("..") &&
      !b.contains(".-") && !b.contains("-.") && !b.matches("""\d+\.\d+\.\d+\.\d+""")
    if shapeOk then Nil else List(err(key, ValidationCode.InvalidValue, "not a valid bucket name"))

  /** S3 key prefix: 1..256 safe chars, ends with `/`, does not start with `/`, no empty, `.` or
    * `..` segment.
    */
  private def prefixErrors(key: String, p: String): List[ValidationError] =
    val segs    = p.stripSuffix("/").split('/').toList
    val shapeOk = p.length <= 256 && p.matches("""[A-Za-z0-9!_.*'()/-]+""") && p.endsWith("/") &&
      !p.startsWith("/") && segs.forall(s => s.nonEmpty && s != "." && s != "..")
    if shapeOk then Nil
    else
      List(
        err(
          key,
          ValidationCode.InvalidValue,
          "S3 prefix must be safe chars ending in '/', not starting with '/', no empty or dot segments"
        )
      )

  /** Reads ONLY the keys a storage loader needs: `aws.*`, the existing `storage.*` bucket and
    * endpoint keys, `models.embedding*`, and the Phase 7 storage keys. It does not read policy,
    * match, hadoop or `storage.vectorIndex`/`storage.dynamoTablePrefix`. Every numeric value is
    * required; there are no code defaults.
    */
  def storage(cfg: ResolvedConfig): Either[List[ValidationError], StorageSettings] =
    val x = Extract(cfg)
    val s = StorageSettings(
      x.str("aws.region"),
      x.opt("aws.accountId").filter(_.trim.nonEmpty),
      S3Layout(
        x.str("storage.dataBucket"),
        x.str("storage.prefix.raw"),
        x.str("storage.prefix.curated"),
        x.str("storage.prefix.graph"),
        x.str("storage.prefix.semanticContext"),
        x.str("storage.prefix.reports"),
        x.str("storage.prefix.logs"),
        x.str("storage.prefix.bulkLoadStaging")
      ),
      NeptuneSettings(
        x.str("storage.neptuneEndpoint"),
        x.str("storage.neptuneReaderEndpoint"),
        x.int("storage.neptunePort"),
        x.str("storage.neptuneLoaderRoleArn"),
        x.int("storage.neptuneQueryTimeoutMs"),
        x.int("storage.neptuneResultRowLimit")
      ),
      DynamoTables(
        x.str("storage.table.runLedger"),
        x.str("storage.table.entityLinkCache"),
        x.str("storage.table.querySession"),
        x.str("storage.table.evidenceBundle"),
        x.str("storage.table.artifactRegistry"),
        x.int("storage.ttl.querySessionSeconds")
      ),
      VectorSettings(
        x.str("storage.vectorBucket"),
        VectorIndexes(
          x.str("storage.vectorIndexes.researcherProfile"),
          x.str("storage.vectorIndexes.collaborationCommunity"),
          x.str("storage.vectorIndexes.paperAbstract"),
          x.str("storage.vectorIndexes.collaborationPath"),
          x.str("storage.vectorIndexes.topicInstitutionSummary")
        ),
        x.str("models.embeddingModelId"),
        x.int("models.embeddingDimensions"),
        x.int("storage.vectorWriteBatchSize")
      ),
      RetrySettings(x.int("storage.retry.maxAttempts"), x.int("storage.retry.baseBackoffMs"))
    )
    if x.errors.nonEmpty then Left(x.errors.toList)
    else
      def bad(key: String, msg: String) = List(err(key, ValidationCode.InvalidValue, msg))
      def positive(key: String, v: Int) = if v >= 1 then Nil else bad(key, "must be >= 1")
      def host(key: String, h: String)  =
        if h.length <= 253 && HostName.matches(h) then Nil
        else bad(key, "must be a host name without scheme, port or path")
      def tableName(key: String, t: String) =
        if t.matches("[A-Za-z0-9_.-]{3,255}") then Nil
        else bad(key, "DynamoDB table name must be 3..255 of [A-Za-z0-9_.-]")
      def indexName(key: String, i: String) =
        if i.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]") && !i.contains("..") then Nil
        else bad(key, "vector index name must be 3..63 lower-case letters, digits, '.' or '-'")
      def distinctNames(group: String, xs: List[String]) =
        if xs.distinct.size == xs.size then Nil else bad(group, "names must be distinct")
      val prefixes = List(
        "storage.prefix.raw"             -> s.s3.rawPrefix,
        "storage.prefix.curated"         -> s.s3.curatedPrefix,
        "storage.prefix.graph"           -> s.s3.graphPrefix,
        "storage.prefix.semanticContext" -> s.s3.semanticContextPrefix,
        "storage.prefix.reports"         -> s.s3.reportsPrefix,
        "storage.prefix.logs"            -> s.s3.logsPrefix,
        "storage.prefix.bulkLoadStaging" -> s.s3.bulkLoadStagingPrefix
      )
      val prefixShape = prefixes.flatMap((k, p) => prefixErrors(k, p))
      val overlap     =
        if prefixShape.nonEmpty then Nil
        else
          prefixes.zipWithIndex.flatMap { case ((k, p), i) =>
            prefixes.zipWithIndex.collectFirst {
              case ((k2, p2), j) if i != j && (p.startsWith(p2) && (p != p2 || j < i)) =>
                err(k, ValidationCode.InvalidValue, s"prefix overlaps $k2")
            }
          }
      val tables = List(
        "storage.table.runLedger"        -> s.dynamo.runLedger,
        "storage.table.entityLinkCache"  -> s.dynamo.entityLinkCache,
        "storage.table.querySession"     -> s.dynamo.querySession,
        "storage.table.evidenceBundle"   -> s.dynamo.evidenceBundle,
        "storage.table.artifactRegistry" -> s.dynamo.artifactRegistry
      )
      val v       = s.vectors.indexes
      val indexes = List(
        "storage.vectorIndexes.researcherProfile"       -> v.researcherProfile,
        "storage.vectorIndexes.collaborationCommunity"  -> v.collaborationCommunity,
        "storage.vectorIndexes.paperAbstract"           -> v.paperAbstract,
        "storage.vectorIndexes.collaborationPath"       -> v.collaborationPath,
        "storage.vectorIndexes.topicInstitutionSummary" -> v.topicInstitutionSummary
      )
      val n          = s.neptune
      val arnAccount = RoleArn.unapplySeq(n.loaderRoleArn).map(_(1))
      val errs       =
        (if s.awsRegion.matches("[a-z]{2}(-[a-z]+)+-[0-9]") then Nil
         else bad("aws.region", "not an AWS region name")) ++
          s.awsAccountId
            .filterNot(_.matches("[0-9]{12}"))
            .toList
            .flatMap(_ => bad("aws.accountId", "must be 12 digits")) ++
          bucketErrors("storage.dataBucket", s.s3.dataBucket) ++
          bucketErrors("storage.vectorBucket", s.vectors.bucket) ++
          prefixShape ++ overlap ++
          host("storage.neptuneEndpoint", n.writerEndpoint) ++
          host("storage.neptuneReaderEndpoint", n.readerEndpoint) ++
          (if n.port >= 1 && n.port <= 65535 then Nil
           else bad("storage.neptunePort", "must be in 1..65535")) ++
          (arnAccount match
            case None =>
              bad(
                "storage.neptuneLoaderRoleArn",
                "must be an IAM role ARN arn:aws...:iam::<12 digits>:role/<name>"
              )
            case Some(acct) if s.awsAccountId.exists(_ != acct) =>
              bad("storage.neptuneLoaderRoleArn", "account does not match aws.accountId")
            case _ => Nil) ++
          positive("storage.neptuneQueryTimeoutMs", n.queryTimeoutMs) ++
          positive("storage.neptuneResultRowLimit", n.resultRowLimit) ++
          tables.flatMap((k, t) => tableName(k, t)) ++
          distinctNames("storage.table", tables.map(_._2)) ++
          positive("storage.ttl.querySessionSeconds", s.dynamo.querySessionTtlSeconds) ++
          indexes.flatMap((k, i) => indexName(k, i)) ++
          distinctNames("storage.vectorIndexes", indexes.map(_._2)) ++
          positive("models.embeddingDimensions", s.vectors.embeddingDimensions) ++
          positive("storage.vectorWriteBatchSize", s.vectors.writeBatchSize) ++
          positive("storage.retry.maxAttempts", s.retry.maxAttempts) ++
          positive("storage.retry.baseBackoffMs", s.retry.baseBackoffMs)
      if errs.isEmpty then Right(s) else Left(errs)

  /** Reads ONLY the `match.*` keys (no graph, bridge, deployment or hadoop keys). Every numeric and
    * boolean value is required; there are no code defaults.
    */
  def entityResolution(cfg: ResolvedConfig): Either[List[ValidationError], ErSettings] =
    val x = Extract(cfg)
    val s = ErSettings(
      x.dbl("match.autoAcceptThreshold"),
      x.dbl("match.reviewThreshold"),
      x.str("match.policyVersion"),
      MentionWeights(
        x.dbl("match.weight.nameSimilarity"),
        x.dbl("match.weight.fullNameEqual"),
        x.dbl("match.weight.sharedCoauthors"),
        x.dbl("match.weight.coauthorJaccard"),
        x.dbl("match.weight.titleTokenJaccard"),
        x.dbl("match.weight.yearProximity"),
        x.dbl("match.weight.sameVenue"),
        x.dbl("match.weight.affiliationJaccard")
      ),
      x.int("match.sharedCoauthorSaturation"),
      x.int("match.yearDecayYears"),
      WorkMatchSettings(
        x.dbl("match.work.autoAcceptThreshold"),
        x.dbl("match.work.reviewThreshold"),
        x.dbl("match.work.weight.title"),
        x.dbl("match.work.weight.year"),
        x.dbl("match.work.weight.firstAuthor"),
        x.dbl("match.work.weight.authorOverlap"),
        x.int("match.work.maxDoiGroupYearDelta")
      ),
      AdjudicationSettings(
        x.bool("match.adjudication.enabled"),
        x.dbl("match.adjudication.bandLow"),
        x.dbl("match.adjudication.bandHigh"),
        x.int("match.adjudication.maxPerRun"),
        x.str("match.adjudication.promptVersion"),
        x.str("match.adjudication.modelVersion")
      )
    )
    if x.errors.nonEmpty then Left(x.errors.toList)
    else
      def bad(key: String, msg: String) = List(err(key, ValidationCode.InvalidValue, msg))
      def weights(group: String, ws: List[(String, Double)]) =
        ws.flatMap((k, v) =>
          Validation.finite(k, v) ++ (if v < 0.0 then bad(k, "must be >= 0") else Nil)
        ) ++
          (if ws.forall((_, v) => !v.isNaN && !v.isInfinite && v >= 0.0) && ws.map(_._2).sum <= 0.0
           then bad(group, "weights must have a sum > 0")
           else Nil)
      def thresholds(autoKey: String, reviewKey: String, auto: Double, review: Double) =
        Validation.confidence(autoKey, auto) ++ Validation.confidence(reviewKey, review) ++
          (if review > auto then bad(reviewKey, s"must be <= $autoKey") else Nil)
      val m       = s.mention
      val w       = s.work
      val a       = s.adjudication
      val bandsOk = !s.reviewThreshold.isNaN && !s.autoAcceptThreshold.isNaN && !a.bandLow.isNaN &&
        !a.bandHigh.isNaN
      val errs =
        thresholds(
          "match.autoAcceptThreshold",
          "match.reviewThreshold",
          s.autoAcceptThreshold,
          s.reviewThreshold
        ) ++
          thresholds(
            "match.work.autoAcceptThreshold",
            "match.work.reviewThreshold",
            w.autoAcceptThreshold,
            w.reviewThreshold
          ) ++
          weights(
            "match.weight",
            List(
              "match.weight.nameSimilarity"     -> m.nameSimilarity,
              "match.weight.fullNameEqual"      -> m.fullNameEqual,
              "match.weight.sharedCoauthors"    -> m.sharedCoauthors,
              "match.weight.coauthorJaccard"    -> m.coauthorJaccard,
              "match.weight.titleTokenJaccard"  -> m.titleTokenJaccard,
              "match.weight.yearProximity"      -> m.yearProximity,
              "match.weight.sameVenue"          -> m.sameVenue,
              "match.weight.affiliationJaccard" -> m.affiliationJaccard
            )
          ) ++
          weights(
            "match.work.weight",
            List(
              "match.work.weight.title"         -> w.weightTitle,
              "match.work.weight.year"          -> w.weightYear,
              "match.work.weight.firstAuthor"   -> w.weightFirstAuthor,
              "match.work.weight.authorOverlap" -> w.weightAuthorOverlap
            )
          ) ++
          (if s.sharedCoauthorSaturation < 1 then
             bad("match.sharedCoauthorSaturation", "must be >= 1")
           else Nil) ++
          (if s.yearDecayYears < 1 then bad("match.yearDecayYears", "must be >= 1") else Nil) ++
          (if w.maxDoiGroupYearDelta < 0 then bad("match.work.maxDoiGroupYearDelta", "must be >= 0")
           else Nil) ++
          (if a.maxPerRun < 0 then bad("match.adjudication.maxPerRun", "must be >= 0") else Nil) ++
          Validation.confidence("match.adjudication.bandLow", a.bandLow) ++
          Validation.confidence("match.adjudication.bandHigh", a.bandHigh) ++
          (if bandsOk && a.bandLow < s.reviewThreshold then
             bad("match.adjudication.bandLow", "must be >= match.reviewThreshold")
           else Nil) ++
          (if bandsOk && a.bandLow > a.bandHigh then
             bad("match.adjudication.bandHigh", "must be >= bandLow")
           else Nil) ++
          (if bandsOk && a.bandHigh > s.autoAcceptThreshold then
             bad("match.adjudication.bandHigh", "must be <= match.autoAcceptThreshold")
           else Nil) ++
          Validation.token("match.policyVersion", s.policyVersion) ++
          Validation.token("match.adjudication.promptVersion", a.promptVersion) ++
          AdjudicationTrace.modelVersionErrors("match.adjudication.modelVersion", a.modelVersion)
      if errs.isEmpty then Right(s) else Left(errs)

  private val EnvVarName = "[A-Z][A-Z0-9_]{2,63}".r

  private val LoopbackHosts = Set("127.0.0.1", "localhost", "::1", "[::1]")

  /** Endpoint URL for one provider: absolute, with a host and without user info, query or fragment;
    * a port, if any, in 1..65535. The host is `allowedHost` over https, or a loopback host over
    * http or https. Errors never echo the value, which could carry a credential.
    */
  private def endpoint(
      key: String,
      v: String,
      allowedHost: String
  ): Either[List[ValidationError], java.net.URI] =
    def bad(msg: String) = Left(List(err(key, ValidationCode.InvalidValue, msg)))
    try
      val u      = new java.net.URI(v)
      val scheme = Option(u.getScheme).map(_.toLowerCase(java.util.Locale.ROOT))
      val host   = Option(u.getHost).map(_.toLowerCase(java.util.Locale.ROOT))
      val port   = u.getPort
      if !u.isAbsolute || u.isOpaque || host.forall(_.isEmpty) then
        bad("must be an absolute URI with a host")
      else if u.getRawUserInfo != null || u.getRawQuery != null || u.getRawFragment != null then
        bad("must not contain user info, a query or a fragment")
      else if port != -1 && (port < 1 || port > 65535) then bad("port must be in 1..65535")
      else
        val loopback = host.exists(LoopbackHosts.contains)
        scheme match
          case Some("https") if loopback || host.contains(allowedHost) => Right(u)
          case Some("http") if loopback                                => Right(u)
          case Some("https")                                           =>
            bad(s"host must be $allowedHost or a loopback host (127.0.0.1, localhost, [::1])")
          case Some("http") =>
            bad("http is allowed only to a loopback host (127.0.0.1, localhost, [::1]); use https")
          case _ => bad("scheme must be https")
    catch case scala.util.control.NonFatal(_) => bad("not a valid URI")

  /** Reads ONLY the `limits.*` keys. All four are required (shipped in the defaults file). */
  def spendCaps(cfg: ResolvedConfig): Either[List[ValidationError], SpendCaps] =
    val x = Extract(cfg)
    val c = SpendCaps(
      x.int("limits.maxModelCalls"),
      x.lng("limits.maxInputTokens"),
      x.lng("limits.maxOutputTokens"),
      x.lng("limits.maxEmbedTokens")
    )
    if x.errors.nonEmpty then Left(x.errors.toList)
    else
      def range(key: String, v: Long, ceiling: Long) =
        if v >= 1 && v <= ceiling then Nil
        else List(err(key, ValidationCode.InvalidValue, s"must be in 1..$ceiling"))
      val errs = range("limits.maxModelCalls", c.maxModelCalls, SpendCaps.MaxModelCallsCeiling) ++
        range("limits.maxInputTokens", c.maxInputTokens, SpendCaps.MaxInputTokensCeiling) ++
        range("limits.maxOutputTokens", c.maxOutputTokens, SpendCaps.MaxOutputTokensCeiling) ++
        range("limits.maxEmbedTokens", c.maxEmbedTokens, SpendCaps.MaxEmbedTokensCeiling)
      if errs.isEmpty then Right(c) else Left(errs)

  /** The DynamoDB table name rule [[storage]] applies, as an error message. */
  private val TableNameRule = "DynamoDB table name must be 3..255 of [A-Za-z0-9_.-]"

  /** The other table name keys; the audit table name must differ from each one that is set. */
  private val AuditDistinctFrom = List(
    "storage.table.runLedger",
    "storage.table.entityLinkCache",
    "storage.table.querySession",
    "storage.table.evidenceBundle",
    "storage.table.artifactRegistry"
  )

  /** Reads ONLY `storage.table.audit` and `storage.ttl.auditSeconds`, plus the other
    * `storage.table.*` names for a distinctness check when they are set. The table name is required
    * (a deployment value with no shipped default) and follows the DynamoDB name rule of
    * [[storage]]. The TTL is required and >= 1; its approved default
    * [[AuditTableSettings.DefaultTtlSeconds]] (30 days) is shipped in the defaults file, not in
    * code.
    */
  def auditTable(cfg: ResolvedConfig): Either[List[ValidationError], AuditTableSettings] =
    val x = Extract(cfg)
    val a = AuditTableSettings(x.str("storage.table.audit"), x.int("storage.ttl.auditSeconds"))
    if x.errors.nonEmpty then Left(x.errors.toList)
    else
      val key   = "storage.table.audit"
      val clash = AuditDistinctFrom.filter(k => x.opt(k).exists(_.trim == a.tableName))
      val errs  =
        (if a.tableName.matches("[A-Za-z0-9_.-]{3,255}") then Nil
         else List(err(key, ValidationCode.InvalidValue, TableNameRule))) ++
          clash.map(k => err(key, ValidationCode.InvalidValue, s"must differ from $k")) ++
          (if a.ttlSeconds >= 1 then Nil
           else List(err("storage.ttl.auditSeconds", ValidationCode.InvalidValue, "must be >= 1")))
      if errs.isEmpty then Right(a) else Left(errs)

  /** Reads ONLY the `models.*` keys and the `limits.*` keys (no aws, storage, policy, match or
    * hadoop keys). Provider, endpoint, key env var NAME, timeout, retry and cap values come from
    * the shipped defaults file unless a higher layer replaces them. The model IDs and
    * `models.embeddingDimensions` are required and have no shipped default. Never reads any API key
    * value.
    */
  def modelClients(cfg: ResolvedConfig): Either[List[ValidationError], ModelClientSettings] =
    val x                    = Extract(cfg)
    val embeddingProviderRaw = x.str("models.embeddingProvider").trim
    val generationProvRaw    = x.str("models.generationProvider").trim
    val embeddingModelId     = x.str("models.embeddingModelId")
    val embeddingDimensions  = x.int("models.embeddingDimensions")
    val generationModelId    = x.str("models.generationModelId")
    val voyageSelected       = embeddingProviderRaw == EmbeddingProvider.Voyage.wire
    val anthropicSelected    = generationProvRaw == GenerationProvider.Anthropic.wire
    val embeddingEndpoint    = x.strIf(voyageSelected, "models.embeddingEndpoint").trim
    val generationEndpoint   = x.strIf(anthropicSelected, "models.generationEndpoint").trim
    val embeddingKeyVar      = x.str("models.embeddingApiKeyEnvVar").trim
    val generationKeyVar     = x.str("models.generationApiKeyEnvVar").trim
    val requestTimeoutMs     = x.int("models.requestTimeoutMs")
    val maxRetries           = x.int("models.maxRetries")
    val caps                 = spendCaps(cfg)
    val extractErrs          = x.errors.toList ++ caps.left.getOrElse(Nil)
    if extractErrs.nonEmpty then Left(extractErrs)
    else
      def bad(key: String, msg: String)   = List(err(key, ValidationCode.InvalidValue, msg))
      val ep                              = EmbeddingProvider.fromWire(embeddingProviderRaw)
      val gp                              = GenerationProvider.fromWire(generationProvRaw)
      def envName(key: String, v: String) =
        if !EnvVarName.matches(v) then
          bad(key, "must be an environment variable NAME ([A-Z][A-Z0-9_]{2,63})")
        else if ModelClientSettings.ForbiddenKeyVarPrefixes.exists(v.startsWith) then
          bad(key, "must not start with AWS_ or SCHOLARCHAIN_")
        else Nil
      // Each endpoint is read and validated only for the provider that uses it; bedrock reads
      // neither.
      val embedUri: Either[List[ValidationError], Option[java.net.URI]] = ep match
        case Some(EmbeddingProvider.Voyage) =>
          endpoint("models.embeddingEndpoint", embeddingEndpoint, ModelClientSettings.VoyageHost)
            .map(Some(_))
        case _ => Right(None)
      val genUri: Either[List[ValidationError], Option[java.net.URI]] = gp match
        case Some(GenerationProvider.Anthropic) =>
          endpoint(
            "models.generationEndpoint",
            generationEndpoint,
            ModelClientSettings.AnthropicHost
          ).map(Some(_))
        case _ => Right(None)
      val errs =
        (if ep.isEmpty then
           bad(
             "models.embeddingProvider",
             s"must be one of ${EmbeddingProvider.values.map(_.wire).mkString(", ")}"
           )
         else Nil) ++
          (if gp.isEmpty then
             bad(
               "models.generationProvider",
               s"must be one of ${GenerationProvider.values.map(_.wire).mkString(", ")}"
             )
           else Nil) ++
          (if embeddingDimensions > 0 then Nil
           else bad("models.embeddingDimensions", "must be > 0")) ++
          embedUri.left.getOrElse(Nil) ++
          genUri.left.getOrElse(Nil) ++
          envName("models.embeddingApiKeyEnvVar", embeddingKeyVar) ++
          envName("models.generationApiKeyEnvVar", generationKeyVar) ++
          (if requestTimeoutMs >= 1 && requestTimeoutMs <= ModelClientSettings.MaxRequestTimeoutMs
           then Nil
           else
             bad(
               "models.requestTimeoutMs",
               s"must be in 1..${ModelClientSettings.MaxRequestTimeoutMs}"
             )) ++
          (if maxRetries >= 0 && maxRetries <= ModelClientSettings.MaxRetriesCeiling then Nil
           else bad("models.maxRetries", s"must be in 0..${ModelClientSettings.MaxRetriesCeiling}"))
      (ep, gp, caps, embedUri, genUri) match
        case (Some(e), Some(g), Right(c), Right(eu), Right(gu)) if errs.isEmpty =>
          Right(
            ModelClientSettings(
              e,
              g,
              embeddingModelId,
              embeddingDimensions,
              generationModelId,
              eu,
              gu,
              embeddingKeyVar,
              generationKeyVar,
              requestTimeoutMs,
              maxRetries,
              c
            )
          )
        case _ => Left(errs)

  /** Both sections; errors from both are reported together. */
  def settings(cfg: ResolvedConfig): Either[List[ValidationError], Settings] =
    (policy(cfg), deployment(cfg)) match
      case (Right(p), Right(d)) => Right(Settings(p, d))
      case (a, b)               => Left(a.left.getOrElse(Nil) ++ b.left.getOrElse(Nil))
