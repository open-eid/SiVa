/*
 * 2026 Riigi Infosüsteemi Amet
 *
 * Licensed under the EUPL, Version 1.1 or – as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "License");
 * You may not use this work except in compliance with the License.
 * You may obtain a copy of the License at:
 *
 * https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is
 * distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and limitations under the License.
 */

package ee.openeid.siva.validation.configuration;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties(prefix = "siva.external-resources.aia")
@Getter
@Setter
public class AIALoaderProperties extends ExternalResourceLoaderProperties {

    @NotNull
    @Min(value = 1, message = "max-urls-per-certificate must be at least 1")
    private Integer maxUrlsPerCertificate = 3;

    @NotNull
    @Min(value = 1, message = "max-requests-per-validation must be at least 1")
    private Integer maxRequestsPerValidation = 10;

    public AIALoaderProperties() {
        super(DataSize.ofMegabytes(1), Duration.ofSeconds(15));
    }
}
