package com.hmdp.dining.support;

import com.hmdp.dto.Result;
import com.hmdp.utils.UserHolder;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/dining/support")
public class DiningSupportController {
    private final DiningAssistant assistant;
    private final DiningKnowledge knowledge;

    public DiningSupportController(DiningAssistant assistant,DiningKnowledge knowledge) {
        this.assistant=assistant;
        this.knowledge=knowledge;
    }

    public static class Question {
        public long shopId;
        public String sessionId;
        public String question;
    }

    @PostMapping("/chat")
    public Result chat(@RequestBody Question form) {
        return Result.ok(assistant.chat(UserHolder.getUser().getId(),form.shopId,form.sessionId,form.question));
    }

    @GetMapping("/search")
    public Result search(@RequestParam long shopId,@RequestParam String query) {
        return Result.ok(knowledge.search(shopId,query));
    }

    @PostMapping("/reservations/{token}/confirm")
    public Result confirm(@PathVariable UUID token) {
        return Result.ok(assistant.confirm(UserHolder.getUser().getId(),token));
    }
}
