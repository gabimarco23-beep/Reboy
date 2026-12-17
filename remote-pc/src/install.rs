//! Windows : au premier lancement, ReBoy Remote s'installe tout seul pour l'utilisateur
//! (sans droits administrateur) et se retrouve ensuite dans le menu Démarrer et sur le Bureau.
//!
//! - copie du programme dans %LOCALAPPDATA%\Programs\ReBoy Remote\ReBoy Remote.exe
//! - raccourcis « ReBoy Remote » dans le menu Démarrer et sur le Bureau
//! - autorisation dans le pare-feu Windows demandée par Windows au premier vrai lancement
//!
//! Le programme installé est ensuite relancé et la copie téléchargée se ferme. Une version plus
//! récente téléchargée remplace l'ancienne de la même façon.

#[cfg(windows)]
pub fn ensure_installed() {
    use std::os::windows::process::CommandExt;
    use std::path::PathBuf;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;

    if std::env::args().any(|a| a == "--no-install") {
        return;
    }
    let Ok(me) = std::env::current_exe() else { return };
    let Some(local) = std::env::var_os("LOCALAPPDATA").map(PathBuf::from) else { return };
    let dir = local.join("Programs").join("ReBoy Remote");
    let target = dir.join("ReBoy Remote.exe");

    let same = |a: &std::path::Path, b: &std::path::Path| {
        match (a.canonicalize(), b.canonicalize()) {
            (Ok(x), Ok(y)) => x == y,
            _ => false,
        }
    };
    if same(&me, &target) {
        return; // déjà la copie installée
    }
    if std::fs::create_dir_all(&dir).is_err() || std::fs::copy(&me, &target).is_err() {
        return; // copie impossible (version installée déjà ouverte…) : on continue depuis ici
    }

    // Raccourcis via PowerShell (WScript.Shell), présent sur tous les Windows 10 / 11.
    let ps_quote = |p: &std::path::Path| p.display().to_string().replace('\'', "''");
    let script = format!(
        "$s = New-Object -ComObject WScript.Shell; \
         foreach ($d in @([Environment]::GetFolderPath('Programs'), [Environment]::GetFolderPath('Desktop'))) {{ \
           $l = $s.CreateShortcut((Join-Path $d 'ReBoy Remote.lnk')); \
           $l.TargetPath = '{exe}'; $l.WorkingDirectory = '{dir}'; \
           $l.Description = 'ReBoy Remote : écran du téléphone sur le PC'; $l.Save() }}",
        exe = ps_quote(&target),
        dir = ps_quote(&dir),
    );
    let _ = std::process::Command::new("powershell")
        .args(["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", &script])
        .creation_flags(CREATE_NO_WINDOW)
        .status();

    // On relance la version installée et on s'arrête.
    if std::process::Command::new(&target).current_dir(&dir).spawn().is_ok() {
        std::process::exit(0);
    }
}

#[cfg(not(windows))]
pub fn ensure_installed() {}
