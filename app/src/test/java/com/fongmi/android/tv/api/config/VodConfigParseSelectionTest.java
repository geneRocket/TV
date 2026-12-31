package com.fongmi.android.tv.api.config;

import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Parse;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class VodConfigParseSelectionTest {
    @Test public void delayedHigherPrioritySourceKeepsBothDefinitionsAndOriginalSelection() {
        VodConfig owner = new VodConfig().config(new MemoryConfig("Shared"));
        Parse cached = parser("Shared"), cachedOnly = parser("Cached only");
        Parse priority = parser("Shared"), priorityOnly = parser("Priority only");
        priority.bindSource(1, "one.jar", 1);
        cached.bindSource(2, "two.jar", 1);
        Parse god = parser("Intelligent");
        owner.setParses(List.of(cached, cachedOnly), god);
        owner.setParses(List.of(priority, priorityOnly, cached, cachedOnly), god);
        assertEquals(List.of(god, priority, priorityOnly, cached, cachedOnly), owner.getParses());
        assertSame(priority, owner.getParses().get(1));
        assertSame(cached, owner.getParse());
        assertEquals("Shared (2)", cached.getName());
        assertSame(cached, owner.getParse("Shared", "2@site"));
        assertSame(priority, owner.getParse("Shared", "1@site"));
        assertEquals("two.jar", owner.getParse().sourceJar());
        assertTrue(cached.isActivated());
        assertFalse(priority.isActivated());
    }

    @Test public void storedSelectionSurvivesMissingSourceAndNameCollisions() {
        Parse a = parser("Shared"), b = parser("Shared"), numbered = parser("Shared (2)");
        a.bindSource(1, "a", 1);
        b.bindSource(2, "b", 1);
        numbered.bindSource(1, "a", 1);
        VodConfig owner = new VodConfig().config(new MemoryConfig(b.selectionKey()));
        owner.setParses(List.of(a, numbered), parser("Intelligent"));
        owner.setParses(List.of(a, b, numbered), parser("Intelligent"));
        assertSame(b, owner.getParse());
        assertEquals("Shared (3)", b.getName());
        assertEquals("Shared", b.originalName());
        assertSame(numbered, owner.getParse("Shared (2)"));
        owner.setParse(a);
        assertEquals(a.selectionKey(), owner.getConfig().getParse());
    }

    @Test public void selectedDuplicateMustBeTheSameObjectAsTheFirstListedDefinition() {
        VodConfig owner = new VodConfig().config(new MemoryConfig("Shared"));
        Parse first = parser("Shared"), duplicate = parser("Shared");
        owner.setParses(List.of(first, duplicate), parser("Intelligent"));
        assertSame(first, owner.getParses().get(1));
        assertSame(first, owner.getParse());
    }

    @Test public void userSelectionSurvivesBackfillAndPointsAtTheRefreshedDefinition() {
        VodConfig owner = new VodConfig().config(new MemoryConfig("Cached"));
        Parse cached = parser("Cached"), god = parser("Intelligent");
        cached.setType(0);
        owner.setParses(List.of(cached), god);
        owner.setParse(cached);
        Parse updatedCached = parser("Cached");
        updatedCached.setType(0);
        owner.setParses(List.of(parser("Priority"), updatedCached), god);
        assertSame(updatedCached, owner.getParse());
        assertTrue(updatedCached.isActivated());
        assertFalse(owner.getParses().get(1).isActivated());
    }

    @Test public void intelligentSelectionSurvivesBackfill() {
        VodConfig owner = new VodConfig().config(new MemoryConfig("Intelligent"));
        Parse firstGod = parser("Intelligent");
        owner.setParses(List.of(parser("Cached")), firstGod);
        owner.setParse(firstGod);
        Parse updatedGod = parser("Intelligent");
        owner.setParses(List.of(parser("Priority"), parser("Cached")), updatedGod);
        assertSame(updatedGod, owner.getParses().get(0));
        assertSame(updatedGod, owner.getParse());
        assertTrue(updatedGod.isActivated());
    }

    @Test public void startupKeepsLegacySelectionRulesForAWebParser() {
        VodConfig owner = new VodConfig().config(new MemoryConfig("Web"));
        Parse web = parser("Web"), god = parser("Intelligent");
        web.setType(0);
        owner.setParses(List.of(web), god);
        assertSame(god, owner.getParse());
    }

    @Test public void scopedWebSelectionRestoresTheMatchingDuplicateAfterRestart() {
        Parse first = parser("Web"), second = parser("Web");
        first.setType(0);
        second.setType(0);
        first.bindSource(1, "a", 1);
        second.bindSource(2, "b", 1);
        VodConfig owner = new VodConfig().config(new MemoryConfig(second.selectionKey()));
        owner.setParses(List.of(first, second), parser("Intelligent"));
        assertSame(second, owner.getParse());
        assertEquals("Web (2)", owner.getParse().getName());
    }

    @Test public void configuredIntelligentParserTakesPrecedenceOverTheSyntheticEntry() {
        VodConfig owner = new VodConfig().config(new MemoryConfig("Intelligent"));
        Parse configured = parser("Intelligent");
        owner.setParses(List.of(configured), parser("Intelligent"));
        assertEquals(1, owner.getParses().size());
        assertSame(configured, owner.getParse());
        assertSame(configured, owner.getParses().get(0));
    }

    @Test public void emptyParserConfigurationDoesNotCreateAnIntelligentEntry() {
        VodConfig owner = new VodConfig().config(new MemoryConfig(""));
        owner.setParses(List.of(), parser("Intelligent"));
        assertTrue(owner.getParses().isEmpty());
    }

    @Test public void aSelectionFromAnOldUiSnapshotUsesTheCurrentDefinition() {
        VodConfig owner = new VodConfig().config(new MemoryConfig("Shared"));
        Parse old = parser("Shared"), current = parser("Shared");
        owner.setParses(List.of(old), parser("Intelligent"));
        owner.setParses(List.of(current), parser("Intelligent"));
        owner.setParse(old);
        assertSame(current, owner.getParse());
        assertTrue(current.isActivated());
    }

    @Test public void automaticSelectionNeverSendsScopedUrlsToAnotherSubscription() {
        VodConfig owner = new VodConfig().config(new MemoryConfig(""));
        Parse json = parser("JSON"), web = parser("Web"), other = parser("Foreign");
        json.setType(1);
        web.setType(0);
        other.setType(1);
        json.bindSource(1, "one", 1);
        web.bindSource(1, "one", 1);
        other.bindSource(2, "two", 1);
        owner.setParses(List.of(other, json, web), parser("Intelligent"));
        List<Parse> snapshot = owner.automaticParses("1@site");
        assertNull(owner.getParse("Foreign", "1@site"));
        assertSame(other, owner.getParse("Foreign", "legacy"));
        assertTrue(owner.automaticParses("3@site").isEmpty());
        assertEquals(owner.getParses(), owner.automaticParses("legacy"));
        owner.setParses(List.of(other), parser("Intelligent"));
        assertEquals(List.of(json), VodConfig.matchingParses(snapshot, 1, "film"));
        assertEquals(List.of(web), VodConfig.matchingParses(snapshot, 0, "film"));
    }

    private static Parse parser(String name) {
        return new PureParse(name);
    }

    private static class PureParse extends Parse {
        private String name;
        PureParse(String name) {
            this.name = name;
            setType(2);
        }
        @Override public String getName() { return name; }
        @Override public void setName(String value) { name = value; }
    }

    private static class MemoryConfig extends Config {
        private String selected;
        MemoryConfig(String selected) { this.selected = selected; }
        @Override public String getParse() { return selected; }
        @Override public void saveParse(String selected) { this.selected = selected; }
    }
}
