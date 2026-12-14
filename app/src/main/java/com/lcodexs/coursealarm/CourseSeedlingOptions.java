package com.lcodexs.coursealarm;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

/** Maps an already identified calendar course to the host SDK's delivery options. */
final class CourseSeedlingOptions {
    private final Object statusBar, notification, aod;
    private final Method getMap, setMap, setPanel, setHide, setMilestone;

    CourseSeedlingOptions(Class<?> type, Object statusBar, Object notification, Object aod) throws NoSuchMethodException {
        this.statusBar = statusBar;
        this.notification = notification;
        this.aod = aod;
        getMap = type.getMethod("getShowHostMap");
        setMap = type.getMethod("setShowHostMap", Map.class);
        setPanel = type.getMethod("setRequestShowPanel", Boolean.class);
        setHide = type.getMethod("setRequestHideStatusBar", boolean.class);
        setMilestone = type.getMethod("setMilestone", boolean.class);
    }

    void apply(Object options, boolean startRequest, boolean astra, boolean routeCapsule, boolean requestAod)
            throws ReflectiveOperationException {
        if (!startRequest) {
            // Null omits the panel command on the wire: neither expand a collapsed panel nor
            // retract one the user opened. Astra deliberately suppresses the native panel.
            setPanel.invoke(options, astra ? Boolean.FALSE : null);
            setMilestone.invoke(options, false);
        } else if (astra) {
            setPanel.invoke(options, Boolean.FALSE);
        }

        boolean addAod = requestAod && aod != null;
        if (!addAod && !routeCapsule) return; // Keep the default host map, including null.
        Map<Object, Object> hosts = new LinkedHashMap<>();
        if (getMap.invoke(options) instanceof Map<?, ?> old) hosts.putAll(old);
        if (addAod) hosts.putIfAbsent(aod, true);
        if (routeCapsule) {
            hosts.put(statusBar, !astra);
            hosts.put(notification, true);
            setHide.invoke(options, astra);
        }
        setMap.invoke(options, hosts);
    }
}
