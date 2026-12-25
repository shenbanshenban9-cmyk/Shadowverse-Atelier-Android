package com.atelier.android;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Objects;

/** Read a local master snapshot and exercise both printings entirely in memory. */
public final class CardPrintingsTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        MasterTable m = new MasterTable(Files.readAllBytes(Paths.get(args[0])));
        long first = 10131320L, second = 10831310L;
        check(m.catalogGroups.containsKey(first) && m.catalogGroups.containsKey(second), "missing print");
        String name = m.name(first);
        check(!name.isEmpty() && name.equals(m.name(second)), "printed name");
        check(m.catalogGroups.keySet().stream().filter(id -> name.equals(m.name(id))).count() == 2, "extra forms");
        check(!m.catalogAliases.get(first).contains(second) && !m.catalogAliases.get(second).contains(first), "alias");
        check(m.packIds.get(first) == 10001 && m.packIds.get(second) == 10008, "pack filter");
        check(m.types.get(second) == 4 && m.jobs.get(second) == 3 && m.costs.get(second) == 1, "stats");
        check(Objects.equals(m.descriptions.get(first), m.descriptions.get(second)), "rules");
        for (long id : new long[]{first, second}) {
            check(m.modOwner(id) == id && m.modOwner(id + 1) == id, "mod owner");
            check(m.modOwner(id + 60000000) == id, "special form owner");
            check(m.artwork.get(id).equals(id + "0"), "art");
            check(!m.catalogGroups.containsKey(id + 1) && !m.catalogGroups.containsKey(id + 60000000), "form");
        }
        float[] before = m.field(first, 0, false);
        float[] test = {0.5f, 0.6f, 0.11f, 0.22f};
        m.setField(second, 0, test);
        m.rename(second, "独立改名");
        MasterTable after = new MasterTable(m.encode());
        check(name.equals(after.name(first)) && "独立改名".equals(after.name(second)), "name isolation");
        check(Arrays.equals(before, after.field(first, 0, false)), "field isolation");
        check(Arrays.equals(test, after.field(second, 0, false)), "field edit");
        System.out.println("PASS " + name + " " + first + " " + second + " separate prints, names, fields and owners");
    }
}
