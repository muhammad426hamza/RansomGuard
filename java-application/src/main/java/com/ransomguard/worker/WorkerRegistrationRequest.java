package com.ransomguard.worker;

import java.util.List;

public record WorkerRegistrationRequest(String name, List<String> capabilities) {
}
