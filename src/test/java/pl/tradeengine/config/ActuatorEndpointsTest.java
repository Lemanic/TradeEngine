package pl.tradeengine.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What deploy.ps1 reads after starting a new jar — {@code /actuator/health} (UP, database included) and
 * {@code /actuator/info} (build.version = the release tag) — and nothing more, plus that prod keeps the actuator on
 * a local-only port.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ActuatorEndpointsTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void healthSaysUpWithoutDetails() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    void infoCarriesTheBuildVersion() throws Exception {
        // build-info.properties is written by the Maven build (spring-boot-maven-plugin, build-info goal); an IDE run
        // that skips Maven has none, and there is nothing to check then.
        assumeTrue(new ClassPathResource("META-INF/build-info.properties").exists(), "no build-info outside Maven");

        mvc.perform(get("/actuator/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.build.version").isNotEmpty());
    }

    @Test
    void nothingElseIsExposed() throws Exception {
        mvc.perform(get("/actuator/env")).andExpect(status().isNotFound());
        mvc.perform(get("/actuator/configprops")).andExpect(status().isNotFound());
        mvc.perform(get("/actuator/beans")).andExpect(status().isNotFound());
    }

    /** The tunnel leads to 8080; the actuator must stay on its own port, bound to the loopback only. */
    @Test
    void prodServesTheActuatorOnALocalOnlyPort() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-prod.yml"));
        Properties prod = yaml.getObject();

        assertThat(prod).isNotNull();
        assertThat(String.valueOf(prod.get("management.server.address"))).isEqualTo("127.0.0.1");
        assertThat(String.valueOf(prod.get("management.server.port"))).isEqualTo("8091");
        assertThat(prod.get("server.port")).as("prod's app port is Spring's default 8080").isNull();
    }
}
