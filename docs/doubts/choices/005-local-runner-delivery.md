# Phase 1 local runner delivery

The workspace and its run history stay in hosted Shiftwork. Phase 1 execution uses an opt-in runner on the owner’s device. A task without an eligible device can use manual handoff on demand, and scheduled work waits for an executable connection. Phase 1 can store encrypted server API keys for the Phase 2 cloud adapters.

The original pairing dialog offered a registry install command. The public registry returned 404 and the checkout contained no runner package. The user chose to build the runner in this repo so the pairing protocol, client, tests, and install instructions can evolve together. The initial command runs the checked-out source. Packaging and distributing an install artifact can follow when there is a release channel.

An external runner could have kept release responsibilities separate, but no available artifact implemented the current pairing, heartbeat, claim and completion contract. Manual-only delivery remains useful without a live provider and retains the same saved-work workflow. Cloud execution remains a later phase.

The runner keeps provider credentials on-device. Its initial adapters produce text without browser, repository or external messaging actions. The browser and runner passed the local integration with a stub provider. A live provider run and hosted Google sign-in still need acceptance evidence.

[Runner guide](../../../runner/README.md) · [Backend tracker](../../../tracker/agents/backend.md)
