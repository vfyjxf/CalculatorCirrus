package dev.vfyjxf.cirrus.api.planning.graph;

import dev.vfyjxf.cirrus.api.content.value.StackKey;

import java.util.Set;

public interface SccTopology {

    int sccIdOf(StackKey resource);

    int sccSize(int sccId);

    boolean isInNonTrivialScc(StackKey resource);

    Set<StackKey> membersOfScc(int sccId);

    int largestSccSize();
}
