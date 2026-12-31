package com.iflytek.skillhub.controller.eval;

import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.CreateEvalTaskRequest;
import com.iflytek.skillhub.dto.EvalLogChunkResponse;
import com.iflytek.skillhub.dto.EvalReportResponse;
import com.iflytek.skillhub.dto.EvalTaskResponse;
import com.iflytek.skillhub.dto.EvalTrajectoryResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.eval.EvalDatasetAppService.AuditContext;
import com.iflytek.skillhub.service.eval.EvalTaskAppService;
import com.iflytek.skillhub.service.eval.EvalTaskAppService.CreatedTaskPlan;
import com.iflytek.skillhub.service.eval.EvalTaskOrchestrator;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dual-prefix REST endpoints ({@code /api/v1/eval/tasks} and {@code /api/web/eval/tasks})
 * for creating, querying, cancelling, and reading logs/reports/trajectories of Agent Skill
 * evaluation tasks.
 */
@RestController
@RequestMapping({"/api/v1/eval/tasks", "/api/web/eval/tasks"})
@ConditionalOnProperty(prefix = "skillhub.eval", name = "enabled", havingValue = "true", matchIfMissing = true)
public class EvalTaskController extends BaseApiController {

    private final EvalTaskAppService taskAppService;
    private final EvalTaskOrchestrator taskOrchestrator;
    private final RequestIdAccessor requestIdAccessor;

    public EvalTaskController(ApiResponseFactory responseFactory,
                              EvalTaskAppService taskAppService,
                              EvalTaskOrchestrator taskOrchestrator,
                              RequestIdAccessor requestIdAccessor) {
        super(responseFactory);
        this.taskAppService = taskAppService;
        this.taskOrchestrator = taskOrchestrator;
        this.requestIdAccessor = requestIdAccessor;
    }

    @Operation(operationId = "createEvalTask",
            summary = "Create and enqueue an evaluation task for a Skill version")
    @RateLimit(category = "eval-task-create", authenticated = 20, anonymous = 0, windowSeconds = 60)
    @PostMapping
    public ApiResponse<EvalTaskResponse> createTask(
            @Valid @RequestBody CreateEvalTaskRequest request,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles,
            HttpServletRequest httpRequest) {
        CreatedTaskPlan plan = taskAppService.createPendingTask(
                request, userId, userNsRoles, platformRoles, auditContext(httpRequest));
        EvalTask task = taskOrchestrator.enqueue(plan);
        return ok("response.success.created", EvalTaskResponse.from(task));
    }

    @Operation(operationId = "listEvalTasks",
            summary = "List evaluation tasks for a Skill")
    @RateLimit(category = "eval-task-read", authenticated = 120, anonymous = 0, windowSeconds = 60)
    @GetMapping
    public ApiResponse<List<EvalTaskResponse>> listTasks(
            @RequestParam("skillId") Long skillId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles) {
        List<EvalTaskResponse> items = taskAppService
                .listTasks(skillId, userId, userNsRoles, platformRoles)
                .stream()
                .map(EvalTaskResponse::from)
                .toList();
        return ok("response.success", items);
    }

    @Operation(operationId = "getEvalTask",
            summary = "Get current status and metadata of an evaluation task")
    @RateLimit(category = "eval-task-read", authenticated = 120, anonymous = 0, windowSeconds = 60)
    @GetMapping("/{taskId}")
    public ApiResponse<EvalTaskResponse> getTask(
            @PathVariable Long taskId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles) {
        return ok("response.success", EvalTaskResponse.from(
                taskAppService.getTask(taskId, userId, userNsRoles, platformRoles)));
    }

    @Operation(operationId = "cancelEvalTask",
            summary = "Cancel an active evaluation task and clean up execution resources")
    @RateLimit(category = "eval-task-cancel", authenticated = 30, anonymous = 0, windowSeconds = 60)
    @PostMapping("/{taskId}/cancel")
    public ApiResponse<EvalTaskResponse> cancelTask(
            @PathVariable Long taskId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles,
            HttpServletRequest httpRequest) {
        EvalTask cancelled = taskOrchestrator.cancelTask(
                taskId, userId, userNsRoles, platformRoles, auditContext(httpRequest));
        return ok("response.success.updated", EvalTaskResponse.from(cancelled));
    }

    @Operation(operationId = "readEvalTaskLogs",
            summary = "Read a bounded slice of execution logs for an evaluation task")
    @RateLimit(category = "eval-task-read", authenticated = 120, anonymous = 0, windowSeconds = 60)
    @GetMapping("/{taskId}/logs")
    public ApiResponse<EvalLogChunkResponse> readTaskLogs(
            @PathVariable Long taskId,
            @RequestParam(value = "offset", defaultValue = "0") long offset,
            @RequestParam(value = "maxBytes", defaultValue = "16384") int maxBytes,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles) {
        return ok("response.success", EvalLogChunkResponse.from(
                taskAppService.readTaskLog(taskId, offset, maxBytes, userId, userNsRoles, platformRoles)));
    }

    @Operation(operationId = "getEvalTaskReport",
            summary = "Read the evaluation report of a completed evaluation task")
    @RateLimit(category = "eval-task-read", authenticated = 120, anonymous = 0, windowSeconds = 60)
    @GetMapping("/{taskId}/report")
    public ApiResponse<EvalReportResponse> getTaskReport(
            @PathVariable Long taskId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles) {
        return ok("response.success", EvalReportResponse.from(
                taskAppService.getTaskReport(taskId, userId, userNsRoles, platformRoles)));
    }

    @Operation(operationId = "readEvalTaskTrajectory",
            summary = "Read the Agent execution trajectory of a completed evaluation task")
    @RateLimit(category = "eval-task-read", authenticated = 60, anonymous = 0, windowSeconds = 60)
    @GetMapping("/{taskId}/trajectory")
    public ApiResponse<EvalTrajectoryResponse> readTaskTrajectory(
            @PathVariable Long taskId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles) {
        return ok("response.success",
                taskAppService.readTaskTrajectory(taskId, userId, userNsRoles, platformRoles));
    }

    private AuditContext auditContext(HttpServletRequest httpRequest) {
        return new AuditContext(
                requestIdAccessor.current(),
                httpRequest.getRemoteAddr(),
                httpRequest.getHeader("User-Agent")
        );
    }
}
