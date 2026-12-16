package com.example.busbooking;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

@AnalyzeClasses(packages = "com.example.busbooking", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
    private static final String BASE = "com.example.busbooking.";

    @ArchTest
    static final ArchRule domainIsIndependent = noClasses()
            .that().resideInAPackage(BASE + "domain..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    BASE + "api..", BASE + "data..", BASE + "business..",
                    BASE + "config..", BASE + "notification..", BASE + "security..",
                    "org.springframework..", "jakarta.persistence..");

    @ArchTest
    static final ArchRule apiUsesBusinessInsteadOfPersistence = noClasses()
            .that().resideInAPackage(BASE + "api..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    BASE + "data..", "org.springframework.data..", "org.springframework.jdbc..",
                    "jakarta.persistence..", "java.sql..", "javax.sql..");

    @ArchTest
    static final ArchRule businessUsesPortsForPersistence = noClasses()
            .that().resideInAPackage(BASE + "business..")
            .should().dependOnClassesThat().resideInAnyPackage(BASE + "data..", BASE + "api..");
}
