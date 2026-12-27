package ci

import "github.com/pyrlyn/ci/pipeline"

pipeline.#Project

// Actions that only this repository uses; the common ones are in github.com/pyrlyn/ci/steps.
pins: {
	actionsSetupGradle: {repo: "gradle/actions/setup-gradle", sha: "ed408507eac070d1f99cc633dbcf757c94c7933a", tag: "v4.4.3"}
	checkoutV4:         {repo: "actions/checkout", sha: "11d5960a326750d5838078e36cf38b85af677262", tag: "v4.4.0"}
	setupJavaV4:        {repo: "actions/setup-java", sha: "cf277c60eb25467037889841efdb72551f06f6c3", tag: "v4.9.1"}
}
