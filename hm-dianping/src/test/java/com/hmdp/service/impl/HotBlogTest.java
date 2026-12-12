package com.hmdp.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Blog;
import com.hmdp.entity.User;
import com.hmdp.mapper.BlogMapper;
import com.hmdp.service.IUserService;
import com.hmdp.utils.UserHolder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static com.hmdp.utils.RedisConstants.BLOG_LIKED_KEY;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@SuppressWarnings("unchecked")
public class HotBlogTest {
    private final BlogServiceImpl service = new BlogServiceImpl();
    private final IUserService users = mock(IUserService.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final Blog first = new Blog().setId(4L).setUserId(2L).setLiked(8);
    private final Blog second = new Blog().setId(5L).setUserId(3L).setLiked(2);

    @Before
    public void setup() {
        UserHolder.removeUser();
        BlogMapper mapper = mock(BlogMapper.class);
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        ReflectionTestUtils.setField(service, "userService", users);
        ReflectionTestUtils.setField(service, "stringRedisTemplate", redis);
        Page<Blog> page = new Page<>(1, 10, 2);
        page.setRecords(List.of(first, second));
        when(mapper.selectPage(any(Page.class), any())).thenReturn(page);
        when(users.getById(2L)).thenReturn(new User().setNickName("作者").setIcon("icon.png"));
    }

    @After
    public void cleanup() {
        UserHolder.removeUser();
    }

    @Test
    public void guestsReadHotNotesWithoutCheckingRedis() {
        Result result = service.queryHotBlog(1);
        assertTrue(result.getSuccess());
        assertEquals(Long.valueOf(2), result.getTotal());
        assertEquals(List.of(first, second), result.getData());
        assertEquals("作者", first.getName());
        assertEquals("icon.png", first.getIcon());
        assertEquals(Integer.valueOf(8), first.getLiked());
        assertEquals(Boolean.FALSE, first.getIsLike());
        assertEquals(Boolean.FALSE, second.getIsLike());
        verifyNoInteractions(redis);
    }

    @Test
    public void deletedOrMissingAuthorDoesNotHideTheNote() {
        first.setUserId(null);
        service.queryHotBlog(1);
        for (Blog note : List.of(first, second)) {
            assertEquals("匿名用户", note.getName());
            assertNull(note.getIcon());
        }
        verify(users, never()).getById(null);
    }

    @Test
    public void signedInViewerStillSeesPersonalizedLikes() {
        UserHolder.saveUser(new UserDTO(42L, "读者", null));
        ZSetOperations<String, String> likes = mock(ZSetOperations.class);
        when(redis.opsForZSet()).thenReturn(likes);
        when(likes.score(BLOG_LIKED_KEY + 4L, "42")).thenReturn(1.0);
        when(likes.score(BLOG_LIKED_KEY + 5L, "42")).thenReturn(null);
        service.queryHotBlog(1);
        assertEquals(Boolean.TRUE, first.getIsLike());
        assertEquals(Boolean.FALSE, second.getIsLike());
    }
}
