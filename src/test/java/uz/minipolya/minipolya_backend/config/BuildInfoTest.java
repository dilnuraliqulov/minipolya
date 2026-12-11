package uz.minipolya.minipolya_backend.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class BuildInfoTest {

    @Test
    void envFollowsTheDeploymentProfileWhenAppEnvIsNotSet() {
        assertThat(BuildInfo.fromProfiles(new String[] {"prod", "atmos"})).isEqualTo("prod");
        assertThat(BuildInfo.fromProfiles(new String[] {"staging", "atmos"})).isEqualTo("staging");
        assertThat(BuildInfo.fromProfiles(new String[] {"dev"})).isEqualTo("dev");
        assertThat(BuildInfo.fromProfiles(new String[] {})).isEqualTo("local");
    }

    @Test
    void appEnvWinsOverTheProfiles() {
        AppProperties properties = new AppProperties();
        properties.getBuild().setEnv(" prod ");
        properties.getBuild().setCommit(" abc123 ");
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("staging");

        BuildInfo info = new BuildInfo(properties, environment);

        assertThat(info.env()).isEqualTo("prod");
        assertThat(info.commit()).isEqualTo("abc123");
        assertThat(info.built()).isEqualTo("unknown");
    }
}
