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

import ee.openeid.siva.validation.security.DefaultZipHandlerRegistration;
import ee.openeid.siva.validation.security.StrictZipContainerHandler;
import eu.europa.esig.dss.asic.common.ZipContainerHandlerBuilder;
import eu.europa.esig.dss.asic.common.ZipUtils;
import eu.europa.esig.dss.model.DSSDocument;
import eu.europa.esig.dss.model.DSSException;
import eu.europa.esig.dss.model.InMemoryDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.REFUSAL_PREFIX;
import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.hiddenEntryArchive;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZipContainerHandlerConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ZipContainerHandlerConfiguration.class);

    @AfterEach
    void restoreDefaultRegistration() {
        DefaultZipHandlerRegistration.restore();
    }

    @Test
    void dssListsAndExtractsThroughTheStrictHandlerOnceTheContextHasStarted() {
        DSSDocument hiddenEntryArchive = new InMemoryDocument(hiddenEntryArchive(), "container.asice");

        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();

            assertThatThrownBy(() -> ZipUtils.getInstance().extractEntryNames(hiddenEntryArchive))
                    .isInstanceOf(DSSException.class)
                    .hasMessageStartingWith(REFUSAL_PREFIX);
            assertThatThrownBy(() -> ZipUtils.getInstance().extractContainerContent(hiddenEntryArchive))
                    .isInstanceOf(DSSException.class)
                    .hasMessageStartingWith(REFUSAL_PREFIX);
        });
    }

    @Test
    void registeredBuilderReturnsTheHandlerBeanOnEveryCall() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            StrictZipContainerHandler bean = context.getBean("strictZipContainerHandler", StrictZipContainerHandler.class);
            ZipContainerHandlerBuilder<?> registeredBuilder = (ZipContainerHandlerBuilder<?>) ReflectionTestUtils
                    .getField(ZipUtils.getInstance(), "zipContainerHandlerBuilder");

            assertThat(registeredBuilder).isNotNull();
            assertThat(registeredBuilder.build()).isSameAs(bean);
            assertThat(registeredBuilder.build()).isSameAs(bean);
        });
    }

}
