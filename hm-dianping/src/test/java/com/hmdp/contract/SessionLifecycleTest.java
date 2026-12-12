package com.hmdp.contract;

import com.hmdp.dto.UserDTO;
import com.hmdp.utils.RefreshTokenIntercepter;
import com.hmdp.utils.UserHolder;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.Assert.assertNull;

public class SessionLifecycleTest {
    @Test
    public void publicRoutesMustNotLeakIdentityWhenAServletThreadIsReused() throws Exception {
        RefreshTokenIntercepter interceptor = new RefreshTokenIntercepter(null);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/shop/1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        UserHolder.saveUser(new UserDTO());
        interceptor.preHandle(request, response, this);
        assertNull(UserHolder.getUser());
        UserHolder.saveUser(new UserDTO());
        interceptor.afterCompletion(request, response, this, new RuntimeException());
        assertNull(UserHolder.getUser());
    }
}
