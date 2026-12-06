package com.pinpop.runtime.application.fixture;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;

/** Test-only non-bootstrap package used to prove the runtime annotation layer rule fails closed. */
public final class RuntimeRoleMisuseFixtures {

	private RuntimeRoleMisuseFixtures() {
	}

	@ApiRuntime
	public static final class ApiMisuse {
	}

	@WorkerRuntime
	public static final class WorkerMisuse {
	}
}
