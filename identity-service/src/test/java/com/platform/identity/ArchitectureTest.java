package com.platform.identity;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class ArchitectureTest {

    private static final JavaClasses CORE_CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.platform.identity");

    private static final ArchRule DOMAIN_MUST_NOT_DEPEND_ON_OTHER_LAYERS_OR_FRAMEWORKS =
            noClasses().that().resideInAPackage("com.platform.identity.domain..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.platform.identity.api..",
                            "com.platform.identity.service..",
                            "com.platform.identity.repository..",
                            "com.platform.identity.messaging..",
                            "com.platform.identity.config..",
                            "com.platform.identity.security..",
                            "org.springframework..",
                            "jakarta.persistence.."
                    );

    private static final ArchRule SERVICE_MUST_NOT_DEPEND_ON_OUTER_LAYERS =
            noClasses().that().resideInAPackage("com.platform.identity.service..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.platform.identity.api..",
                            "com.platform.identity.repository..",
                            "com.platform.identity.messaging..",
                            "com.platform.identity.config..",
                            "com.platform.identity.security..",
                            "org.springframework.security..",
                            "com.nimbusds.."
                    );

    private static final ArchRule REPOSITORY_MUST_NOT_DEPEND_ON_OUTER_LAYERS =
            noClasses().that().resideInAPackage("com.platform.identity.repository..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.platform.identity.api..",
                            "com.platform.identity.service..",
                            "com.platform.identity.messaging..",
                            "com.platform.identity.config.."
                    );

    private static final ArchRule API_MUST_NOT_BE_ACCESSED_BY_OTHER_LAYERS =
            noClasses().that().resideInAnyPackage(
                            "com.platform.identity.service..",
                            "com.platform.identity.domain..",
                            "com.platform.identity.repository..",
                            "com.platform.identity.messaging.."
                    )
                    .should().dependOnClassesThat().resideInAPackage("com.platform.identity.api..");

    private static final ArchRule API_MUST_NOT_DEPEND_ON_REPOSITORY_OR_MESSAGING =
            noClasses().that().resideInAPackage("com.platform.identity.api..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.platform.identity.repository..",
                            "com.platform.identity.messaging.."
                    );

    private static final ArchRule MESSAGING_MUST_NOT_BE_ACCESSED_BY_OUTER_LAYERS =
            noClasses().that().resideInAnyPackage(
                            "com.platform.identity.api..",
                            "com.platform.identity.service..",
                            "com.platform.identity.domain..",
                            "com.platform.identity.repository.."
                    )
                    .should().dependOnClassesThat().resideInAPackage("com.platform.identity.messaging..");

    private static final ArchRule MESSAGING_MUST_NOT_DEPEND_ON_API_OR_REPOSITORY =
            noClasses().that().resideInAPackage("com.platform.identity.messaging..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.platform.identity.api..",
                            "com.platform.identity.repository.."
                    );

    private static final ArchRule DOMAIN_AND_SERVICE_MUST_NOT_DEPEND_ON_RAW_RUNTIME_EXCEPTION =
            noClasses().that().resideInAnyPackage(
                            "com.platform.identity.domain..",
                            "com.platform.identity.service.."
                    )
                    .and().doNotHaveFullyQualifiedName("com.platform.identity.domain.exception.PlatformException")
                    .should().dependOnClassesThat()
                    .haveFullyQualifiedName("java.lang.RuntimeException");

    private static final ArchRule DOMAIN_AND_SERVICE_MUST_NOT_DEPEND_ON_ILLEGAL_ARGUMENT_EXCEPTION =
            noClasses().that().resideInAnyPackage(
                            "com.platform.identity.domain..",
                            "com.platform.identity.service.."
                    )
                    .should().dependOnClassesThat()
                    .haveFullyQualifiedName("java.lang.IllegalArgumentException");

    private static final ArchRule RESPONSES_MUST_NOT_EXPOSE_PASSWORDS =
            com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields().that().areDeclaredInClassesThat()
                    .haveSimpleNameEndingWith("Response")
                    .should().haveNameMatching("(?i).*password.*");

    @Test
    void responsesMustNeverExposeAPasswordOrItsHash() {
        RESPONSES_MUST_NOT_EXPOSE_PASSWORDS.check(CORE_CLASSES);
    }

    @Test
    void domainMustNotDependOnOtherLayersOrFrameworks() {
        DOMAIN_MUST_NOT_DEPEND_ON_OTHER_LAYERS_OR_FRAMEWORKS.check(CORE_CLASSES);
    }

    @Test
    void serviceMustNotDependOnOuterLayers() {
        SERVICE_MUST_NOT_DEPEND_ON_OUTER_LAYERS.check(CORE_CLASSES);
    }

    @Test
    void repositoryMustNotDependOnOuterLayers() {
        REPOSITORY_MUST_NOT_DEPEND_ON_OUTER_LAYERS.check(CORE_CLASSES);
    }

    @Test
    void apiMustNotBeAccessedByOtherLayers() {
        API_MUST_NOT_BE_ACCESSED_BY_OTHER_LAYERS.check(CORE_CLASSES);
    }

    @Test
    void apiMustNotDependOnRepositoryOrMessaging() {
        API_MUST_NOT_DEPEND_ON_REPOSITORY_OR_MESSAGING.check(CORE_CLASSES);
    }

    @Test
    void messagingMustNotBeAccessedByOuterLayers() {
        MESSAGING_MUST_NOT_BE_ACCESSED_BY_OUTER_LAYERS.check(CORE_CLASSES);
    }

    @Test
    void messagingMustNotDependOnApiOrRepository() {
        MESSAGING_MUST_NOT_DEPEND_ON_API_OR_REPOSITORY.check(CORE_CLASSES);
    }

    @Test
    void domainAndServiceMustNotDependOnRawRuntimeException() {
        DOMAIN_AND_SERVICE_MUST_NOT_DEPEND_ON_RAW_RUNTIME_EXCEPTION.check(CORE_CLASSES);
    }

    @Test
    void domainAndServiceMustNotDependOnIllegalArgumentException() {
        DOMAIN_AND_SERVICE_MUST_NOT_DEPEND_ON_ILLEGAL_ARGUMENT_EXCEPTION.check(CORE_CLASSES);
    }

    @Test
    void restControllersLiveInTheApiControllerPackage() {
        classes().that().areAnnotatedWith(org.springframework.web.bind.annotation.RestController.class)
                .should().resideInAPackage("com.platform.identity.api.controller").check(CORE_CLASSES);
    }

    @Test
    void controllerAdviceLivesInTheApiAdvicePackage() {
        classes().that().areAnnotatedWith(org.springframework.web.bind.annotation.RestControllerAdvice.class)
                .should().resideInAPackage("com.platform.identity.api.advice").check(CORE_CLASSES);
    }

    @Test
    void servletFiltersLiveInTheApiFilterPackage() {
        classes().that().areAssignableTo(org.springframework.web.filter.OncePerRequestFilter.class)
                .and().resideInAPackage("com.platform.identity.api..")
                .should().resideInAPackage("com.platform.identity.api.filter").check(CORE_CLASSES);
    }

    @Test
    void requestAndResponseDtosLiveInTheApiDtoPackage() {
        classes().that().haveSimpleNameEndingWith("Request").or().haveSimpleNameEndingWith("Response")
                .and().resideInAPackage("com.platform.identity.api..").and().areTopLevelClasses()
                .should().resideInAPackage("com.platform.identity.api.dto").check(CORE_CLASSES);
    }

    @Test
    void nothingMayDependOnRedis() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                "org.springframework.data.redis..", "io.lettuce..", "redis.clients..").check(CORE_CLASSES);
    }
}
