package scholarchain.storage

import scholarchain.core.*

/** The storage loader's own provenance, recorded next to the input provenance of the manifest: the
  * git commit of the storage build that ran the load (a constructor argument of every loader,
  * supplied by the caller and checked by [[LoadGuard.admitLoader]]) and the effective parameters
  * the load ran with.
  */
final case class LoaderProvenance(codeVersion: String, parameters: Map[String, String]):
  private def paramsJson: ujson.Obj =
    ujson.Obj.from(parameters.toSeq.sortBy(_._1).map((k, v) => k -> ujson.Str(v)))

  /** Run-record form: `{"codeVersion": ..., "parameters": {...}}`. */
  def json: ujson.Obj = ujson.Obj("codeVersion" -> codeVersion, "parameters" -> paramsJson)

  /** Ledger detail form: `loaderCodeVersion` and `loaderParameters` (JSON text). */
  def ledgerDetail: Map[String, String] =
    Map("loaderCodeVersion" -> codeVersion, "loaderParameters" -> ujson.write(paramsJson))

/** Effective parameters of a load, taken from [[StorageSettings]] (config only) and from the
  * service bounds the loaders apply. Bound names carry `unverified.` because the values are not yet
  * checked against current AWS documentation.
  */
object LoaderParameters:
  def common(s: StorageSettings): Map[String, String] = Map(
    "storage.retry.maxAttempts"          -> s.retry.maxAttempts.toString,
    "storage.retry.baseBackoffMs"        -> s.retry.baseBackoffMs.toString,
    "storage.vectorWriteBatchSize"       -> s.vectors.writeBatchSize.toString,
    "storage.neptuneResultRowLimit"      -> s.neptune.resultRowLimit.toString,
    "storage.neptuneQueryTimeoutMs"      -> s.neptune.queryTimeoutMs.toString,
    "rowChecks.maxReportedErrors"        -> RowChecks.MaxReportedErrors.toString,
    "unverified.dynamo.maxItemBytes"     -> DynamoLimits.MaxItemBytesUnverified.toString,
    "unverified.s3.maxUserMetadataBytes" -> ObjectMeta.MaxUserMetadataBytesUnverified.toString
  )

  def neptune(s: StorageSettings): Map[String, String] = common(s) ++ Map(
    "neptune.bulk.format"                            -> NeptuneBulkFlags.Format,
    "neptune.bulk.failOnError"                       -> NeptuneBulkFlags.FailOnError.toString,
    "neptune.bulk.updateSingleCardinalityProperties" ->
      NeptuneBulkFlags.UpdateSingleCardinalityProperties.toString,
    "neptune.bulk.queueRequest" -> NeptuneBulkFlags.QueueRequest.toString
  )

  def vectors(s: StorageSettings): Map[String, String] = common(s) ++ Map(
    "models.embeddingModelId"               -> s.vectors.embeddingModelId,
    "models.embeddingDimensions"            -> s.vectors.embeddingDimensions.toString,
    "unverified.s3vectors.maxMetadataBytes" -> S3VectorsLimits.MaxMetadataBytesUnverified.toString,
    "unverified.s3vectors.maxFilterableMetadataBytes" ->
      S3VectorsLimits.MaxFilterableMetadataBytesUnverified.toString,
    "unverified.s3vectors.maxMetadataKeys" -> S3VectorsLimits.MaxMetadataKeysUnverified.toString,
    "unverified.s3vectors.minDimension"    -> S3VectorsLimits.MinDimensionUnverified.toString,
    "unverified.s3vectors.maxDimension"    -> S3VectorsLimits.MaxDimensionUnverified.toString,
    "unverified.s3vectors.maxKeyLength"    -> S3VectorsLimits.MaxKeyLengthUnverified.toString
  )
