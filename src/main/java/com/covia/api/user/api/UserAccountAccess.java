package com.covia.api.user.api;

import java.util.Collection;
import java.util.Map;

public interface UserAccountAccess {

    boolean lockAndCheckActive(Long userId);

    Map<Long, String> lockActiveDisplayNames(Collection<Long> userIds);
}
