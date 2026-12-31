package es.retolab;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Superficie local (protegida por LocalApiFilter) para detectar, seleccionar el navegador
 * personal externo y persistir el estado del asistente inicial de Algora Desktop.
 */
@RestController
@RequestMapping("/api/v1/desktop")
class DesktopBrowserApi {
    record SelectBrowserRequest(String browserId) {}

    record WizardStateRequest(boolean completed, boolean skipped) {}

    private final DesktopBrowserService service;

    DesktopBrowserApi(DesktopBrowserService service) {
        this.service = service;
    }

    @GetMapping("/browsers")
    DesktopBrowserService.BrowserCatalogResponse listBrowsers() {
        return service.listBrowsers();
    }

    @PutMapping("/browser")
    DesktopBrowserService.SelectBrowserResult selectBrowser(
            @RequestHeader(Api.WORKSPACE) UUID workspace,
            @Valid @RequestBody SelectBrowserRequest request) {
        return service.selectBrowser(workspace, request.browserId());
    }

    @PutMapping("/wizard")
    DesktopBrowserService.BrowserCatalogResponse updateWizard(
            @RequestHeader(Api.WORKSPACE) UUID workspace,
            @Valid @RequestBody WizardStateRequest request) {
        return service.updateWizard(workspace, request.completed(), request.skipped());
    }
}
