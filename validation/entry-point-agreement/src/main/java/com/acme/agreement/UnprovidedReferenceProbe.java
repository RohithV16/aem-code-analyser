package com.acme.agreement;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * A mandatory @Reference to a service nothing registers: AEM-QUAL-008, severity ERROR. The proof
 * script accepts this one in the baseline, which is what makes it pass under all three entry points
 * before the control removes the flag.
 */
interface UnprovidedService {
    String name();
}

@Component(service = UnprovidedReferenceProbe.class)
class UnprovidedReferenceProbe {

    @Reference
    private UnprovidedService unprovidedService;

    public String go() {
        return unprovidedService.name();
    }
}
