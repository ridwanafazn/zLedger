package com.kiosq.zledger.architecture;

import com.kiosq.zledger.catalog.CatalogItems;
import com.kiosq.zledger.catalog.CatalogPort;
import com.kiosq.zledger.catalog.ProductQuery;
import com.kiosq.zledger.catalog.ProductResponse;
import com.kiosq.zledger.inventory.InsufficientStockException;
import com.kiosq.zledger.inventory.OrderStock;
import com.kiosq.zledger.inventory.StockPort;
import com.kiosq.zledger.order.OrderExpiredException;
import com.kiosq.zledger.order.PriceChangedException;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.belongToAnyOf;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * Menjaga batas Clean Architecture agar tidak melenceng seiring pertumbuhan kode.
 */
@AnalyzeClasses(packages = "com.kiosq.zledger", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule controllers_must_not_access_repositories =
            noClasses().that().resideInAPackage("..controller..")
                    .should().dependOnClassesThat().resideInAPackage("..repository..");

    @ArchTest
    static final ArchRule domain_must_not_depend_on_outer_layers =
            noClasses().that().resideInAPackage("..domain..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "..controller..", "..service..", "..repository..", "..infrastructure..");

    @ArchTest
    static final ArchRule services_must_not_depend_on_controllers =
            noClasses().that().resideInAPackage("..service..")
                    .should().dependOnClassesThat().resideInAPackage("..controller..");

    @ArchTest
    static final ArchRule repositories_must_not_depend_on_services =
            noClasses().that().resideInAPackage("..repository..")
                    .should().dependOnClassesThat().resideInAPackage("..service..");

    /** Antar modul hanya lewat port (ADR-011). Isi modul lain package-private; ini menjaga yang terpaksa publik. */
    @ArchTest
    static final ArchRule stock_is_reached_through_its_port =
            noClasses().that().resideOutsideOfPackage("..inventory..")
                    .should().dependOnClassesThat(resideInAPackage("..inventory..")
                            .and(not(belongToAnyOf(StockPort.class, OrderStock.class, InsufficientStockException.class))));

    @ArchTest
    static final ArchRule catalog_does_not_know_other_modules =
            noClasses().that().resideInAPackage("..catalog..")
                    .should().dependOnClassesThat().resideInAnyPackage("..inventory..", "..storefront..");

    @ArchTest
    static final ArchRule catalog_is_reached_through_its_port =
            noClasses().that().resideOutsideOfPackage("..catalog..")
                    .should().dependOnClassesThat(resideInAPackage("..catalog..").and(not(belongToAnyOf(
                            CatalogPort.class, CatalogItems.class, ProductQuery.class, ProductResponse.class))));

    /** Pembelian, tabung, dan waralaba memakai modul lain lewat port; tidak ada yang memakai mereka. */
    @ArchTest
    static final ArchRule operations_are_leaves =
            noClasses().that().resideOutsideOfPackages("..procurement..", "..asset..", "..franchise..")
                    .should().dependOnClassesThat().resideInAnyPackage("..procurement..", "..asset..", "..franchise..");

    @ArchTest
    static final ArchRule operations_do_not_know_each_other =
            slices().matching("com.kiosq.zledger.(procurement|asset|franchise)..").should().notDependOnEachOther();

    /** Stok, katalog, dan ledger tidak tahu apa itu pesanan; hanya penerjemah kesalahan HTTP yang mengenal modulnya. */
    @ArchTest
    static final ArchRule nothing_depends_on_orders =
            noClasses().that().resideOutsideOfPackage("..order..")
                    .should().dependOnClassesThat(resideInAPackage("..order..")
                            .and(not(belongToAnyOf(OrderExpiredException.class, PriceChangedException.class))));

    @ArchTest
    static final ArchRule nothing_depends_on_the_storefront =
            noClasses().that().resideOutsideOfPackage("..storefront..")
                    .should().dependOnClassesThat().resideInAPackage("..storefront..");
}
