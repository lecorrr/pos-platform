package platform.pos.functions.operator

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestStreamHandler
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.postgresql.ds.PGSimpleDataSource
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient
import java.io.InputStream
import java.io.OutputStream

/**
 * The only program that knows the password of the database owner. Whoever may invoke it is decided by IAM. A failure is
 * an exception, which the caller of Lambda sees as `FunctionError`.
 */
class OperatorHandler : RequestStreamHandler {
    private val secrets = SecretsManagerClient.builder().httpClient(UrlConnectionHttpClient.create()).build()

    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) {
        val command = Operator.parse(input.readAllBytes().decodeToString())
        context.logger.log("Running ${command::class.simpleName}")
        val owner = PGSimpleDataSource().apply {
            setURL(environment("DB_URL"))
            user = environment("DB_OWNER")
            // Read each time, so a new password needs no new deployment.
            password = secret("OWNER_SECRET", "POS_OWNER_PASSWORD")
            // The details of an error quote the row, and nobody's address belongs in a log.
            logServerErrorDetail = false
        }
        val answer = Operator(owner) { secret("APP_SECRET", "POS_DB_PASSWORD") }.run(command)
        output.write(Operator.write(answer).encodeToByteArray())
    }

    private fun environment(name: String): String = System.getenv(name) ?: error("$name is not set")

    private fun secret(variable: String, key: String): String {
        val text = secrets.getSecretValue { it.secretId(environment(variable)) }.secretString()
        return Json.parseToJsonElement(text).jsonObject.getValue(key).jsonPrimitive.content
    }
}
