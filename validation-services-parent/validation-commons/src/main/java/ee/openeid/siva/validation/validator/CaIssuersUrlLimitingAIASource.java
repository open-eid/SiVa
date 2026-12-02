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

package ee.openeid.siva.validation.validator;

import eu.europa.esig.dss.model.x509.CertificateToken;
import eu.europa.esig.dss.spi.client.http.DataLoader;
import eu.europa.esig.dss.spi.x509.aia.DefaultAIASource;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * AIA source that tries at most {@code maxUrlsPerCertificate} distinct CA issuers URLs of a
 * certificate, in the order they appear in the certificate.
 * <p>
 * {@link DefaultAIASource} tries every URL of the certificate until one of them returns
 * certificates. The certificate comes from the validated document, so the number of its URLs is
 * not limited otherwise. URLs with a protocol that is not accepted do not count.
 */
@Slf4j
public class CaIssuersUrlLimitingAIASource extends DefaultAIASource {

    private final int maxUrlsPerCertificate;

    public CaIssuersUrlLimitingAIASource(DataLoader dataLoader, int maxUrlsPerCertificate) {
        super(dataLoader);
        this.maxUrlsPerCertificate = maxUrlsPerCertificate;
    }

    @Override
    protected List<String> getCAIssuersUrls(CertificateToken certificateToken) {
        // One more than the limit, to know whether there are more: neither the copy nor distinct()
        // holds more URLs than that, however many the certificate has
        List<String> urls = super.getCAIssuersUrls(certificateToken).stream()
                .distinct()
                .limit(maxUrlsPerCertificate + 1L)
                .toList();
        if (urls.size() <= maxUrlsPerCertificate) {
            return urls;
        }
        // The DSS ID, not the subject: the subject of a signer certificate holds personal data
        log.warn("Certificate {} has more than {} distinct CA issuers URLs, only the first {} are tried",
                certificateToken.getDSSIdAsString(), maxUrlsPerCertificate, maxUrlsPerCertificate);
        return urls.subList(0, maxUrlsPerCertificate);
    }
}
