package onboarding.bff.configs

import com.google.protobuf.util.JsonFormat
import com.google.recaptchaenterprise.v1.Assessment
import com.google.recaptchaenterprise.v1.CreateAssessmentRequest
import com.google.recaptchaenterprise.v1.RecaptchaEnterpriseServiceGrpc
import io.grpc.Server
import io.grpc.ServerBuilder
import io.grpc.Status
import io.grpc.stub.StreamObserver
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager
import java.util.concurrent.CopyOnWriteArrayList

class FakeRecaptcha : RecaptchaEnterpriseServiceGrpc.RecaptchaEnterpriseServiceImplBase() {
    val requests = CopyOnWriteArrayList<CreateAssessmentRequest>()

    @Volatile
    private var status = Status.OK

    @Volatile
    private var responseFile = "passed.json"

    @Volatile
    private var delayMillis = 0L

    fun answerWith(
        responseFile: String,
        delayMillis: Long = 0,
    ) {
        this.status = Status.OK
        this.responseFile = responseFile
        this.delayMillis = delayMillis
    }

    fun failWith(status: Status) {
        this.status = status
        this.delayMillis = 0
    }

    override fun createAssessment(
        request: CreateAssessmentRequest,
        responseObserver: StreamObserver<Assessment>,
    ) {
        requests += request
        Thread.sleep(delayMillis)
        if (!status.isOk) {
            responseObserver.onError(status.asRuntimeException())
            return
        }
        responseObserver.onNext(readAssessment())
        responseObserver.onCompleted()
    }

    private fun readAssessment(): Assessment {
        val json = javaClass.getResource("/recaptcha/$responseFile")!!.readText()
        val assessment = Assessment.newBuilder()
        JsonFormat.parser().merge(json, assessment)
        return assessment.build()
    }
}

class RecaptchaTestResource : QuarkusTestResourceLifecycleManager {
    private val fake = FakeRecaptcha()
    private lateinit var server: Server

    override fun start(): Map<String, String> {
        server =
            ServerBuilder
                .forPort(0)
                .addService(fake)
                .build()
                .start()

        return mapOf(
            "onboarding.challenge.recaptcha-google.project-id" to "test-project",
            "onboarding.challenge.recaptcha-google.site-key" to "test-site-key",
            "onboarding.challenge.recaptcha-google.credentials-file" to "not-used-by-the-fake",
            "onboarding.challenge.recaptcha-google.timeout" to "PT2S",
            "test.recaptcha.port" to server.port.toString(),
        )
    }

    override fun inject(testInjector: QuarkusTestResourceLifecycleManager.TestInjector) {
        testInjector.injectIntoFields(
            fake,
            QuarkusTestResourceLifecycleManager.TestInjector.MatchesType(FakeRecaptcha::class.java),
        )
    }

    override fun stop() {
        server.shutdownNow()
    }
}
