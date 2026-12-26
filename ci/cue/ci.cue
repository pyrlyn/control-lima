package ci

import "github.com/pyrlyn/ci/pipeline"

// `build` also bundles the wasmJs app into the CLI jar, so one job covers the web build too.
// A pull request starts CI once, when it is opened or marked ready for review; drafts and later pushes
// start nothing. Comment `/ci` or `run ci` on the pull request to run it for the last commit (ci-command.yml).
workflows: ci: {
	name: "CI"
	on: {
		push: branches:      ["main"]
		pull_request: types: pipeline.#PullRequestTypes
		workflow_dispatch: null
	}
	permissions: contents: "read"
	// A pull request and the manual runs on its branch share a group, so a new run replaces the old one.
	concurrency: pipeline.#Concurrency & {#push: "sha", "cancel-in-progress": "${{ github.event_name != 'push' }}"}
	jobs: {
		workflows: pipeline.#Generated
		build: {
			name:              "Build and test"
			if:                pipeline.#NotDraft
			"runs-on":         "ubuntu-latest"
			"timeout-minutes": 30
			steps: [{
				name: "Checkout"
				uses: pins.checkoutV4.ref
			}, {
				name: "Set up JDK 21"
				uses: pins.setupJavaV4.ref
				with: {
					distribution:   "temurin"
					"java-version": 21
				}
			}, {
				name: "Set up Gradle"
				uses: pins.actionsSetupGradle.ref
			}, {
				name: "Build and test"
				run:  "./gradlew build :cli:installDist --console=plain"
			}, {
				name: "Web app is packaged"
				run:  "unzip -l cli/build/libs/cli-*.jar | grep -q 'web/index.html'"
			}]
		}
		"manual-result": pipeline.#ManualResult & {needs: ["workflows", "build"]}
	}
}
