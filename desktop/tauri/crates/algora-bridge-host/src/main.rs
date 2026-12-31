use algora_bridge_host::{run_stdio_loop, HostConfig};

fn main() {
    let config = match HostConfig::from_args(std::env::args().skip(1)) {
        Ok(cfg) => cfg,
        Err(msg) => {
            eprintln!("algora-bridge-host: {msg}");
            std::process::exit(2);
        }
    };
    if let Err(err) = run_stdio_loop(config) {
        eprintln!("algora-bridge-host: {err}");
        std::process::exit(1);
    }
}
