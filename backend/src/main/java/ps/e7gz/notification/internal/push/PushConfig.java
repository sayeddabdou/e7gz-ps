package ps.e7gz.notification.internal.push;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import ps.e7gz.common.observability.OperationalMeters;
import ps.e7gz.common.observability.OperationalMeters.Provider;
import ps.e7gz.common.observability.OperationalMeters.ProviderOutcome;

/** The push adapter of the worker, which alone sends notifications (arch 12 section 1.3). */
@Configuration(proxyBeanMethods = false)
@Profile("worker")
@EnableConfigurationProperties(PushProperties.class)
class PushConfig {

    @Bean
    PushSender pushSender(PushProperties properties, RestClient.Builder builder, ObjectMapper json, Clock clock) {
        PushSender sender = switch (properties.provider()) {
            case LOG -> new LoggingPushSender();
            case FCM -> fcm(properties.fcm(), builder, json, clock);
        };
        OperationalMeters.registerProvider(Provider.PUSH);
        // Every call is timed and counted (arch 11 section 5.3; the Sev-2 push success rate, E7-100).
        return (token, message) -> OperationalMeters.provider(Provider.PUSH, () -> sender.send(token, message),
                result -> switch (result) {
                    case PushSender.PushResult.Sent sent -> ProviderOutcome.SENT;
                    case PushSender.PushResult.InvalidToken invalid -> ProviderOutcome.REFUSED;
                    case PushSender.PushResult.Transient failed -> ProviderOutcome.FAILED;
                });
    }

    private static PushSender fcm(PushProperties.Fcm fcm, RestClient.Builder builder, ObjectMapper json, Clock clock) {
        if (fcm.serviceAccount() == null || fcm.serviceAccount().isBlank()) {
            throw new IllegalStateException(
                    "e7gz.push.provider is fcm but e7gz.push.fcm.service-account (E7GZ_FCM_SERVICE_ACCOUNT) is missing");
        }
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(fcm.connectTimeout());
        requestFactory.setReadTimeout(fcm.readTimeout());
        RestClient http = builder.clone().baseUrl(fcm.baseUrl().toString()).requestFactory(requestFactory).build();
        FcmAccessTokens tokens = new FcmAccessTokens(
                FcmAccessTokens.ServiceAccount.parse(fcm.serviceAccount(), json),
                builder.clone().requestFactory(requestFactory).build(), json, clock);
        return new FcmPushSender(http, tokens, json);
    }
}
