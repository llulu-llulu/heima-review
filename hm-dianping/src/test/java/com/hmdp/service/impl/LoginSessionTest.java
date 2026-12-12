package com.hmdp.service.impl;

import com.hmdp.entity.User;
import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.assertEquals;

public class LoginSessionTest {
    @Test
    public void firstVisitDoesNotRequireProfileOrAuditFields() {
        User user = new User().setId(7L).setNickName("visitor").setIcon(null);
        assertEquals(Map.of("id", "7", "nickName", "visitor"), UserServiceImpl.sessionFields(user));
    }

    @Test
    public void existingUsersOnlyCachePublicProfileFields() {
        User user = new User().setId(8L).setNickName("regular").setIcon("/imgs/avatar.png")
                .setPhone("13800000000").setPassword("never-in-session");
        assertEquals(Map.of("id", "8", "nickName", "regular", "icon", "/imgs/avatar.png"),
                UserServiceImpl.sessionFields(user));
    }
}
