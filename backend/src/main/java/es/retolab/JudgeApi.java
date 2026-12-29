package es.retolab;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class JudgeApi {
    private final JudgeSubmissions submissions;

    JudgeApi(JudgeSubmissions submissions) {
        this.submissions = submissions;
    }

    @GetMapping("/judge/profile")
    JudgeSubmissions.ProfileStatus profile() {
        return submissions.profileStatus();
    }

    @PutMapping("/judge/profile")
    JudgeSubmissions.ProfileStatus updateProfile(@RequestHeader(Api.WORKSPACE) UUID workspace,
                                                 @Valid @RequestBody JudgeSubmissions.UpdateProfile request) {
        boolean lookupEnabled = Boolean.TRUE.equals(request.lookupEnabled());
        return JudgeSubmissions.ProfileStatus.from(
                submissions.updateProfile(workspace, request.accountId(), lookupEnabled));
    }

    @DeleteMapping("/judge/profile")
    ResponseEntity<Void> deleteProfile(@RequestHeader(Api.WORKSPACE) UUID workspace) {
        submissions.deleteProfile(workspace);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/problems/{id}/judge-submissions")
    List<JudgeSubmissions.Intent> list(@PathVariable int id, @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "false") boolean blockingAutoSubmit) {
        if (page < 0 || page > 40000) throw Api.invalid("La página no es válida.");
        if (blockingAutoSubmit) return submissions.blockingAutoSubmit(id);
        return submissions.listByProblem(id, page);
    }

    @PostMapping("/problems/{id}/judge-submissions")
    ResponseEntity<JudgeSubmissions.Intent> prepare(@PathVariable int id,
                                                    @RequestHeader(Api.WORKSPACE) UUID workspace,
                                                    @Valid @RequestBody JudgeSubmissions.PrepareRequest request) {
        JudgeSubmissions.PrepareResult result = submissions.prepare(id, workspace, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.intent());
    }

    @GetMapping("/judge-submissions/{id}")
    JudgeSubmissions.Intent get(@PathVariable UUID id) {
        return submissions.get(id);
    }

    @PostMapping("/judge-submissions/{id}/reconcile")
    JudgeSubmissions.Intent reconcile(@PathVariable UUID id,
                                      @RequestHeader(Api.WORKSPACE) UUID workspace,
                                      @Valid @RequestBody JudgeSubmissions.ReconcileRequest request) {
        return submissions.reconcile(id, workspace, request);
    }

    @PostMapping("/judge-submissions/{id}/ownership-receipt")
    JudgeSubmissions.Intent submitOwnershipReceipt(@PathVariable UUID id,
                                                   @RequestHeader(Api.WORKSPACE) UUID workspace,
                                                   @Valid @RequestBody JudgeSubmissions.SubmitReceiptRequest request) {
        return submissions.submitOwnershipReceipt(id, workspace, request);
    }

    @PostMapping("/judge-submissions/{id}/confirm")
    JudgeSubmissions.ConfirmResult confirm(@PathVariable UUID id,
                                           @RequestHeader(Api.WORKSPACE) UUID workspace,
                                           @Valid @RequestBody JudgeSubmissions.ConfirmRequest request) {
        return submissions.confirm(id, workspace, request);
    }

    @DeleteMapping("/judge-submissions/{id}")
    JudgeSubmissions.Intent cancel(@PathVariable UUID id,
                                   @RequestHeader(Api.WORKSPACE) UUID workspace) {
        return submissions.cancel(id, workspace);
    }

    @GetMapping("/problems/{id}/official-links")
    List<JudgeSubmissions.JudgeLink> officialLinks(@PathVariable int id) {
        return submissions.officialLinks(id);
    }
}
