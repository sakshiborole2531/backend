package com.gxp.appstudio.web;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.domain.ApplicationRelease;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.security.CurrentActor;
import com.gxp.appstudio.service.StudioService;
import com.gxp.appstudio.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The design workspace of the original application, and the release of designs to live use. */
@RestController
@RequestMapping("/api/v1/studio")
public class StudioController {

    public record Document(@NotNull String content) {
    }

    public record ReleaseRequest(@NotBlank String key, @NotBlank @Size(max = 1000) String notes) {
    }

    public record ReleaseDecision(boolean approve, @NotNull @Size(max = 1000) String comment, @NotNull Integer version, @NotBlank @Size(max = 200) String password) {
    }

    public record Release(Long id, String code, String name, String version, String notes, String hash, String requestedBy, Instant requestedAt, String status, String decidedBy, Instant decidedAt,
            String comment, Integer rowVersion) {
        static Release of(ApplicationRelease item) {
            return new Release(item.id, item.code, item.name, item.versionNo, item.notes, item.configHash, item.requestedBy, item.requestedAt, item.status, item.decidedBy, item.decidedAt, item.comment, item.version);
        }
    }

    private final StudioService studio;
    private final UserService users;
    private final CurrentActor current;

    public StudioController(StudioService studio, UserService users, CurrentActor current) {
        this.studio = studio;
        this.users = users;
        this.current = current;
    }

    @GetMapping("/documents")
    public Map<String, String> load() {
        return studio.load(current.get());
    }

    @PutMapping("/documents/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void save(@PathVariable("key") String key, @Valid @RequestBody Document document) {
        studio.save(current.get(), key, document.content());
    }

    @DeleteMapping("/documents/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("key") String key) {
        studio.delete(current.get(), key);
    }

    @PostMapping("/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reset(@Valid @RequestBody ApplicationController.ReasonOnly request) {
        studio.reset(current.get(), request.reason());
    }

    @GetMapping("/candidates")
    public List<StudioService.Candidate> candidates() {
        return studio.candidates(current.get());
    }

    @GetMapping("/releases")
    public List<Release> releases() {
        return studio.releases(current.get()).stream().map(Release::of).toList();
    }

    @PostMapping("/releases")
    @ResponseStatus(HttpStatus.CREATED)
    public Release request(@Valid @RequestBody ReleaseRequest request) {
        return Release.of(studio.request(current.get(), request.key(), request.notes()));
    }

    @PostMapping("/releases/{id}/decision")
    public Release decide(@PathVariable("id") Long id, @Valid @RequestBody ReleaseDecision request, HttpServletRequest http) {
        Actor actor = current.get();
        actor.require("val.approve");
        if (!users.confirm(actor, request.password(), http.getRemoteAddr())) {
            throw ApiException.invalid("The signature was not accepted.", Map.of("password", "The password is not correct."));
        }
        return Release.of(studio.decide(actor, id, request.approve(), request.comment(), request.version()));
    }
}
