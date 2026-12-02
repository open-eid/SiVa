/*
 * Copyright 2026 Riigi Infosüsteemi Amet
 *
 * Licensed under the EUPL, Version 1.1 or – as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 * https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the Licence is
 * distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and limitations under the Licence.
 */

package ee.openeid.siva.validation.configuration;

import ee.openeid.siva.validation.validator.AIADownloadBudgetScope;
import ee.openeid.siva.validation.validator.AIASourceFactory;
import ee.openeid.siva.validation.validator.CaIssuersUrlLimitingAIASource;
import ee.openeid.siva.validation.validator.ValidationDownloadBudget;
import ee.openeid.siva.validation.validator.ExternalResourceWatchdog;
import ee.openeid.siva.validation.validator.TimeBoundedDataLoader;
import eu.europa.esig.dss.service.http.proxy.ProxyConfig;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration
@EnableConfigurationProperties(AIALoaderProperties.class)
@Import(ExternalResourceWatchdogConfiguration.class)
public class AIALoaderConfiguration {

    @Bean
    public AIASourceFactory aiaSourceFactory(AIALoaderProperties properties, ProxyConfig proxyConfig, ExternalResourceWatchdog watchdog) {
        return () -> {
            TimeBoundedDataLoader dataLoader = new TimeBoundedDataLoader(
                    watchdog, properties.getMaxDownloadDuration(), properties.maxResponseSizeBytes(), properties.getAcceptedProtocols(),
                    AIADownloadBudgetScope.downloadBudget(() -> new ValidationDownloadBudget(
                            properties.getMaxRequestsPerValidation(), properties.getMaxDownloadDurationPerValidation())));
            dataLoader.setProxyConfig(proxyConfig);
            dataLoader.setTimeoutConnection(properties.connectTimeoutMillis());
            dataLoader.setTimeoutResponse(properties.readTimeoutMillis());
            dataLoader.setTimeoutSocket(properties.readTimeoutMillis());

            CaIssuersUrlLimitingAIASource aiaSource = new CaIssuersUrlLimitingAIASource(
                    dataLoader, properties.getMaxUrlsPerCertificate());
            aiaSource.setAcceptedProtocols(properties.getAcceptedProtocols());
            return aiaSource;
        };
    }
}
