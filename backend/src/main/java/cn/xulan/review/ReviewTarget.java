package cn.xulan.review;

import cn.xulan.core.*;

/** The decision and its domain changes share the command transaction. */
public interface ReviewTarget {
    boolean handles(String type);
    String apply(Actor actor, Row approval, Row snapshot, String status, boolean confirmed);
}
