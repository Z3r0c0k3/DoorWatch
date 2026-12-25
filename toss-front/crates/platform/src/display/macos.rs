use super::{Display, UNSTABLE, origins, validate};
use std::{ffi::c_void, ptr, sync::Mutex};

// CGRect is a CGPoint and CGSize, each a pair of CGFloat (double on 64-bit Macs).
#[repr(C)]
struct Rect {
    x: f64,
    y: f64,
    width: f64,
    height: f64,
}

#[repr(C)]
struct UuidBytes([u8; 16]);

type Config = *mut c_void;
const FOR_SESSION: u32 = 1; // kCGConfigureForSession
static CHANGE: Mutex<()> = Mutex::new(());

#[link(name = "CoreGraphics", kind = "framework")]
unsafe extern "C" {
    fn CGGetActiveDisplayList(max: u32, ids: *mut u32, count: *mut u32) -> i32;
    fn CGMainDisplayID() -> u32;
    fn CGDisplayIsInMirrorSet(id: u32) -> u32;
    fn CGDisplayIsBuiltin(id: u32) -> u32;
    fn CGDisplayBounds(id: u32) -> Rect;
    fn CGBeginDisplayConfiguration(config: *mut Config) -> i32;
    fn CGConfigureDisplayOrigin(config: Config, id: u32, x: i32, y: i32) -> i32;
    fn CGCancelDisplayConfiguration(config: Config) -> i32;
    fn CGCompleteDisplayConfiguration(config: Config, option: u32) -> i32;
}

#[link(name = "ColorSync", kind = "framework")]
unsafe extern "C" {
    fn CGDisplayCreateUUIDFromDisplayID(id: u32) -> *const c_void;
}

#[link(name = "CoreFoundation", kind = "framework")]
unsafe extern "C" {
    fn CFUUIDGetUUIDBytes(uuid: *const c_void) -> UuidBytes;
    fn CFRelease(value: *const c_void);
}

fn display_key(id: u32) -> Result<String, String> {
    // SAFETY: ColorSync returns a retained CFUUID or null. Extract a value copy
    // before releasing the Create-rule reference exactly once.
    let bytes = unsafe {
        let uuid = CGDisplayCreateUUIDFromDisplayID(id);
        if uuid.is_null() {
            return Err(UNSTABLE.into());
        }
        let bytes = CFUUIDGetUUIDBytes(uuid);
        CFRelease(uuid);
        bytes.0
    };
    if bytes == [0; 16] {
        return Err(UNSTABLE.into());
    }
    let mut key = format!("{:032x}", u128::from_be_bytes(bytes));
    for at in [20, 16, 12, 8] {
        key.insert(at, '-');
    }
    Ok(key)
}

/// Return a complete extended desktop or fail closed, even for hardware mirrors
/// where CoreGraphics lists only one active member of the mirrored set.
pub fn active() -> Result<Vec<Display>, String> {
    let mut ids = [0u32; 64];
    let mut count = 0;
    // SAFETY: the array is writable for exactly the capacity supplied. If it
    // fills up, abort instead of configuring a possibly truncated display list.
    let status = unsafe { CGGetActiveDisplayList(ids.len() as u32, ids.as_mut_ptr(), &mut count) };
    if status != 0 || count as usize >= ids.len() {
        return Err(UNSTABLE.into());
    }
    let main = unsafe { CGMainDisplayID() };
    let mut displays = Vec::with_capacity(count as usize);
    for &id in &ids[..count as usize] {
        // SAFETY: these queries accept a CoreGraphics display ID by value.
        let (mirrored, builtin, rect) = unsafe {
            (
                CGDisplayIsInMirrorSet(id) != 0,
                CGDisplayIsBuiltin(id) != 0,
                CGDisplayBounds(id),
            )
        };
        if mirrored {
            return Err("Mac에서 화면 미러링을 끄고 확장 디스플레이로 설정해 주세요.".into());
        }
        let (x, y) = (rect.x as i32, rect.y as i32);
        let (width, height) = (rect.width as u32, rect.height as u32);
        if rect.x != x as f64
            || rect.y != y as f64
            || rect.width != width as f64
            || rect.height != height as f64
        {
            return Err(UNSTABLE.into());
        }
        displays.push(Display {
            id,
            key: display_key(id)?,
            builtin,
            main: id == main,
            x,
            y,
            width,
            height,
        });
    }
    validate(&displays)?;
    Ok(displays)
}

/// Apply only the origins, in one session-scoped transaction. Re-resolve the
/// UUID under the same lock for both local and paired commands.
pub fn set_main(key: &str) -> Result<(), String> {
    let _change = CHANGE.lock().map_err(|_| UNSTABLE)?;
    let before = active()?;
    let positions = origins(&before, key)?;
    if positions.is_empty() {
        return Ok(());
    }
    let mut config = ptr::null_mut();
    // SAFETY: config is writable and never used unless Begin succeeds.
    if unsafe { CGBeginDisplayConfiguration(&mut config) } != 0 || config.is_null() {
        return Err("Mac에서 디스플레이 설정을 시작하지 못했어요.".into());
    }
    // SAFETY: config stays local. Every branch either cancels or completes
    // exactly once. Complete consumes the handle even if the commit fails.
    let staged = positions
        .into_iter()
        .all(|(id, x, y)| unsafe { CGConfigureDisplayOrigin(config, id, x, y) == 0 });
    // Reject hot-plug, mirroring or a concurrent manual change. Non-primary
    // display enumeration order is not part of the layout.
    let unchanged = staged && active().is_ok_and(|now| {
        now.len() == before.len() && now.iter().all(|display| before.contains(display))
    });
    if !unchanged {
        unsafe { CGCancelDisplayConfiguration(config) };
        return Err(UNSTABLE.into());
    }
    if unsafe { CGCompleteDisplayConfiguration(config, FOR_SESSION) } != 0 {
        return Err("Mac에서 주 디스플레이를 바꾸지 못했어요. 전체 화면 앱을 닫고 다시 시도해 주세요.".into());
    }
    if !active()?.iter().any(|d| d.main && d.key == key) {
        return Err("Mac에서 주 디스플레이 변경 결과를 확인하지 못했어요.".into());
    }
    Ok(())
}
