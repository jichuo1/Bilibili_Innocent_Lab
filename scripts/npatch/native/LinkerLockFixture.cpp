// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

extern "C" void bil_linker_lock_fixture();

__attribute__((constructor)) static void hold_linker_lock() {
    bil_linker_lock_fixture();
}
