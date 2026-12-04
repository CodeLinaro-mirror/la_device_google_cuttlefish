//
// Copyright (C) 2024 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

//! Weaver TA core for Cuttlefish.

use std::os::fd::OwnedFd;

/// FFI wrapper around [`weaver_cf::ta_main`].
///
/// # Safety
///
/// `fd_in`, `fd_out`, and `snapshot_fd` are passed across the FFI boundary as `OwnedFd`, so the
/// caller must ensure they are valid, open file descriptors and must not use or close them after
/// the call (ownership is transferred to Rust). `storage_path` must be a valid, non-null pointer
/// to a null-terminated C string that remains valid and unmodified for the duration of the call
/// (it does not need to be a valid filesystem path for memory safety; invalid paths result in
/// normal I/O errors). `trm` must be a valid pointer to a `TpmResourceManager` that remains valid
/// for the duration of the call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn weaver_ta_main(
    fd_in: OwnedFd,
    fd_out: OwnedFd,
    storage_path: *const libc::c_char, // Path to the JSON file used to persist slot state.
    trm: *mut libc::c_void,
    snapshot_fd: OwnedFd,
) {
    // SAFETY: The caller guarantees `storage_path` is a valid, non-null pointer to a
    // null-terminated C string that remains valid and unmodified during this call.
    let storage_path =
        unsafe { std::ffi::CStr::from_ptr(storage_path) }.to_string_lossy().into_owned();
    let snapshot_socket = std::os::unix::net::UnixStream::from(snapshot_fd);
    // SAFETY: The caller guarantees `trm` is a valid `TpmResourceManager` pointer for the duration
    // of the call as the only safety precondition of `weaver_cf::ta_main` (`fd_in`, `fd_out`, and
    // `snapshot_fd` are already safe `OwnedFd` values whose FFI preconditions are satisfied at
    // function entry, and `storage_path` has been converted to a `String`).
    unsafe { weaver_cf::ta_main(fd_in.into(), fd_out.into(), storage_path, trm, snapshot_socket) }
}
