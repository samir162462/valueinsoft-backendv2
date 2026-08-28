package com.example.valueinsoftbackend.DatabaseRequests.DbPOS;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DbPosProductCommandRepositoryTest {

    @Test
    void latinOnlyProductNamePopulatesEnglishCatalogName() {
        DbPosProductCommandRepository.ProductLocalizedNames names =
                DbPosProductCommandRepository.resolveLocalizedNames("Iphone 13");

        assertNull(names.nameAr());
        assertEquals("Iphone 13", names.nameEn());
    }

    @Test
    void arabicOnlyProductNamePopulatesArabicCatalogName() {
        DbPosProductCommandRepository.ProductLocalizedNames names =
                DbPosProductCommandRepository.resolveLocalizedNames("آيفون 13");

        assertEquals("آيفون 13", names.nameAr());
        assertNull(names.nameEn());
    }

    @Test
    void mixedProductNameRemainsSearchableInBothCatalogLanguages() {
        DbPosProductCommandRepository.ProductLocalizedNames names =
                DbPosProductCommandRepository.resolveLocalizedNames("آيفون iPhone 13");

        assertEquals("آيفون iPhone 13", names.nameAr());
        assertEquals("آيفون iPhone 13", names.nameEn());
    }
}
