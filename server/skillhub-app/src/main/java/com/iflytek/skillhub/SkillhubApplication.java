package com.iflytek.skillhub;

import com.iflytek.skillhub.bootstrap.BuiltinSkillProperties;
import com.iflytek.skillhub.config.AuthoringProperties;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.config.FeishuDirectoryProperties;
import com.iflytek.skillhub.config.LdapSyncProperties;
import com.iflytek.skillhub.config.ProfileFieldPolicyProperties;
import com.iflytek.skillhub.config.ProfileModerationProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Main Spring Boot entry point for the SkillHub backend application.
 */
@SpringBootApplication
@EnableConfigurationProperties({
        BuiltinSkillProperties.class,
        ProfileModerationProperties.class,
        ProfileFieldPolicyProperties.class,
        AuthoringProperties.class,
        DirectoryProvisioningProperties.class,
        FeishuDirectoryProperties.class,
        LdapSyncProperties.class
})
public class SkillhubApplication {
    public static void main(String[] args) {
        SpringApplication.run(SkillhubApplication.class, args);
    }
}
