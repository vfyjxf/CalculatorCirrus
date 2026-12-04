package dev.vfyjxf.cirrus.api.recipe.database.search;

import dev.vfyjxf.cirrus.api.recipe.database.search.RecipeDatabaseSearchDocument.ContentKind;
import dev.vfyjxf.cirrus.api.recipe.database.search.RecipeDatabaseSearchDocument.ContentTerm;
import dev.vfyjxf.cirrus.api.recipe.search.CirrusSearchFields;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RecipeDatabaseSearchDocumentTest {

    @Test
    void mergeContentPreservesOrderSumsDuplicatesAndScalesPastSmallListThreshold() {
        NormalizedTextDictionary dict = new NormalizedTextDictionary();
        RecipeDatabaseSearchDocument.Builder builder = RecipeDatabaseSearchDocument.builder(dict);

        builder.searchableContent(CirrusSearchFields.in, "Iron Ingot", 2.0, ContentKind.itemName);
        builder.searchableContent(CirrusSearchFields.in, "iron ingot", 3.5, ContentKind.itemName);
        builder.searchableContent(CirrusSearchFields.in, "iron ingot", 1.0, ContentKind.itemId);
        for (int i = 0; i < 24; i++) {
            builder.searchableContent(CirrusSearchFields.in, "Item " + i, 1.0, ContentKind.itemName);
        }
        builder.searchableContent(CirrusSearchFields.in, "ITEM 20", 4.0, ContentKind.itemName);

        RecipeDatabaseSearchDocument doc = builder.build();
        ContentTerm[] terms = doc.contentTerms(CirrusSearchFields.in);
        assertEquals(26, terms.length);
        assertEquals("Iron Ingot", terms[0].value());
        assertEquals(5.5, terms[0].amount(), 1e-9);
        assertEquals(ContentKind.itemName, terms[0].kind());
        assertEquals("iron ingot", terms[1].value());
        assertEquals(1.0, terms[1].amount(), 1e-9);
        assertEquals(ContentKind.itemId, terms[1].kind());
        assertEquals("Item 20", terms[22].value());
        assertEquals(5.0, terms[22].amount(), 1e-9);

        // Second build on the same thread reuses pooled scratch cleanly.
        RecipeDatabaseSearchDocument doc2 = RecipeDatabaseSearchDocument.builder(dict)
                .searchableContent(CirrusSearchFields.out, "Gold Ingot", 7.0, ContentKind.itemName)
                .build();
        assertEquals(0, doc2.contentTerms(CirrusSearchFields.in).length);
        ContentTerm[] outTerms = doc2.contentTerms(CirrusSearchFields.out);
        assertEquals(1, outTerms.length);
        assertEquals("Gold Ingot", outTerms[0].value());
        assertEquals(7.0, outTerms[0].amount(), 1e-9);
    }
}
