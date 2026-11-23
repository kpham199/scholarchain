package scholarchain.storagevisibility

import org.scalatest.funsuite.AnyFunSuite
import scala.compiletime.testing.typeChecks

/** Compiled OUTSIDE the `scholarchain.storage` package, like rag or services code: the raw
  * openCypher adapter and the Neptune endpoint clients must not be reachable; the only read path is
  * `AwsStorage.graphReader` (F12).
  */
class StorageVisibilitySpec extends AnyFunSuite:
  test("F12: raw Neptune query adapter and Neptune clients are not visible outside storage") {
    assert(!typeChecks("scholarchain.storage.aws.NeptuneQueryAdapter(null)"))
    assert(!typeChecks("scholarchain.storage.aws.AwsClients.neptuneWriter(null, null)"))
    assert(!typeChecks("scholarchain.storage.aws.AwsClients.neptuneReader(null, null)"))
    assert(typeChecks("scholarchain.storage.aws.AwsStorage.graphReader(null, null)"))
  }
