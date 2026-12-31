use crate::framing::{validate_strict_json_bytes, FrameError};
use serde::{Deserialize, Serialize};
use std::fmt;

pub const PROTOCOL_VERSION: u8 = 1;
pub const HOST_NAME: &str = "es.algora.judge_bridge";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProtocolError {
    Frame(FrameError),
    InvalidVersion(u8),
    InvalidField(&'static str),
    CallerMismatch,
}

impl fmt::Display for ProtocolError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Frame(err) => write!(f, "{err}"),
            Self::InvalidVersion(v) => write!(f, "versión de protocolo no admitida: {v}"),
            Self::InvalidField(field) => write!(f, "campo inválido: {field}"),
            Self::CallerMismatch => write!(f, "identificador de extensión no coincide con el origen invocador"),
        }
    }
}

impl std::error::Error for ProtocolError {}

impl From<FrameError> for ProtocolError {
    fn from(err: FrameError) -> Self {
        Self::Frame(err)
    }
}

pub fn is_valid_extension_id(id: &str) -> bool {
    id.len() == 32 && id.bytes().all(|b| (b'a'..=b'p').contains(&b))
}

pub fn is_valid_request_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 64
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

pub fn is_valid_nonce(nonce: &str) -> bool {
    nonce.len() >= 8
        && nonce.len() <= 64
        && nonce
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'))
}

pub fn is_valid_safe_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 80
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-' | b':'))
}

/// Extrae el ID de extensión del argumento de origen que entrega Chromium (`chrome-extension://<id>/`).
pub fn validate_caller_origin_arg(raw: &str) -> Option<String> {
    let rest = raw.strip_prefix("chrome-extension://")?;
    let id = rest.strip_suffix('/').unwrap_or(rest);
    if is_valid_extension_id(id) {
        Some(id.to_string())
    } else {
        None
    }
}

#[derive(Debug, Clone, Deserialize, PartialEq, Eq)]
#[serde(tag = "type", deny_unknown_fields)]
pub enum ClientMessage {
    #[serde(rename = "HELLO")]
    Hello {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "requestId")]
        request_id: String,
        #[serde(rename = "extensionId")]
        extension_id: String,
        #[serde(default)]
        nonce: Option<String>,
    },
    #[serde(rename = "PING")]
    Ping {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "requestId")]
        request_id: String,
    },
    #[serde(rename = "GET_STATUS")]
    GetStatus {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "requestId")]
        request_id: String,
    },
    #[serde(rename = "ACK")]
    Ack {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "requestId")]
        request_id: String,
    },
}

pub fn parse_client_message(raw: &[u8]) -> Result<ClientMessage, ProtocolError> {
    let text = validate_strict_json_bytes(raw)?;
    let msg: ClientMessage = serde_json::from_str(text)
        .map_err(|err| FrameError::InvalidJson(err.to_string()))?;
    match &msg {
        ClientMessage::Hello {
            protocol_version,
            request_id,
            extension_id,
            nonce,
        } => {
            if *protocol_version != PROTOCOL_VERSION {
                return Err(ProtocolError::InvalidVersion(*protocol_version));
            }
            if !is_valid_request_id(request_id) {
                return Err(ProtocolError::InvalidField("requestId"));
            }
            if !is_valid_extension_id(extension_id) {
                return Err(ProtocolError::InvalidField("extensionId"));
            }
            if let Some(n) = nonce {
                if !is_valid_nonce(n) {
                    return Err(ProtocolError::InvalidField("nonce"));
                }
            }
        }
        ClientMessage::Ping {
            protocol_version,
            request_id,
        }
        | ClientMessage::GetStatus {
            protocol_version,
            request_id,
        }
        | ClientMessage::Ack {
            protocol_version,
            request_id,
        } => {
            if *protocol_version != PROTOCOL_VERSION {
                return Err(ProtocolError::InvalidVersion(*protocol_version));
            }
            if !is_valid_request_id(request_id) {
                return Err(ProtocolError::InvalidField("requestId"));
            }
        }
    }
    Ok(msg)
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "type")]
pub enum HostMessage {
    #[serde(rename = "HELLO_ACK")]
    HelloAck {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "requestId")]
        request_id: String,
        #[serde(rename = "appOnline")]
        app_online: bool,
        #[serde(rename = "bridgePort")]
        bridge_port: Option<u16>,
        #[serde(rename = "extensionAuthorized")]
        extension_authorized: bool,
    },
    #[serde(rename = "BRIDGE_READY")]
    BridgeReady {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "bridgePort")]
        bridge_port: u16,
    },
    #[serde(rename = "WAKE_PENDING")]
    WakePending {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "intentId")]
        intent_id: String,
        #[serde(rename = "problemId")]
        problem_id: u32,
    },
    #[serde(rename = "SESSION_REVOKED")]
    SessionRevoked {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        reason: String,
    },
    #[serde(rename = "SESSION_EXPIRED")]
    SessionExpired {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
    },
    #[serde(rename = "PONG")]
    Pong {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "requestId")]
        request_id: String,
    },
    #[serde(rename = "ERROR")]
    Error {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "requestId", skip_serializing_if = "Option::is_none")]
        request_id: Option<String>,
        code: String,
        message: String,
    },
}

impl HostMessage {
    pub fn error(request_id: Option<String>, code: &str, message: &str) -> Self {
        Self::Error {
            protocol_version: PROTOCOL_VERSION,
            request_id,
            code: code.to_string(),
            message: message.to_string(),
        }
    }
}

#[derive(Debug, Clone, Deserialize, PartialEq, Eq)]
#[serde(tag = "type", deny_unknown_fields)]
pub enum BackendEvent {
    #[serde(rename = "BRIDGE_READY")]
    BridgeReady {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "bridgePort")]
        bridge_port: u16,
    },
    #[serde(rename = "WAKE_PENDING")]
    WakePending {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "intentId")]
        intent_id: String,
        #[serde(rename = "problemId")]
        problem_id: u32,
    },
    #[serde(rename = "SESSION_REVOKED")]
    SessionRevoked {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        reason: String,
    },
    #[serde(rename = "SESSION_EXPIRED")]
    SessionExpired {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
    },
    #[serde(rename = "PONG")]
    Pong {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        #[serde(rename = "requestId", default)]
        request_id: String,
    },
    #[serde(rename = "ERROR")]
    Error {
        #[serde(rename = "protocolVersion")]
        protocol_version: u8,
        code: String,
        message: String,
    },
}

pub fn parse_backend_event(line: &[u8]) -> Result<HostMessage, ProtocolError> {
    let text = validate_strict_json_bytes(line)?;
    let ev: BackendEvent = serde_json::from_str(text)
        .map_err(|err| FrameError::InvalidJson(err.to_string()))?;
    match ev {
        BackendEvent::BridgeReady {
            protocol_version,
            bridge_port,
        } => {
            if protocol_version != PROTOCOL_VERSION {
                return Err(ProtocolError::InvalidVersion(protocol_version));
            }
            if bridge_port == 0 {
                return Err(ProtocolError::InvalidField("bridgePort"));
            }
            Ok(HostMessage::BridgeReady {
                protocol_version,
                bridge_port,
            })
        }
        BackendEvent::WakePending {
            protocol_version,
            intent_id,
            problem_id,
        } => {
            if protocol_version != PROTOCOL_VERSION {
                return Err(ProtocolError::InvalidVersion(protocol_version));
            }
            if !is_valid_safe_id(&intent_id) {
                return Err(ProtocolError::InvalidField("intentId"));
            }
            if problem_id == 0 {
                return Err(ProtocolError::InvalidField("problemId"));
            }
            Ok(HostMessage::WakePending {
                protocol_version,
                intent_id,
                problem_id,
            })
        }
        BackendEvent::SessionRevoked {
            protocol_version,
            reason,
        } => {
            if protocol_version != PROTOCOL_VERSION {
                return Err(ProtocolError::InvalidVersion(protocol_version));
            }
            if !is_valid_safe_id(&reason) {
                return Err(ProtocolError::InvalidField("reason"));
            }
            Ok(HostMessage::SessionRevoked {
                protocol_version,
                reason,
            })
        }
        BackendEvent::SessionExpired { protocol_version } => {
            if protocol_version != PROTOCOL_VERSION {
                return Err(ProtocolError::InvalidVersion(protocol_version));
            }
            Ok(HostMessage::SessionExpired { protocol_version })
        }
        BackendEvent::Pong {
            protocol_version,
            request_id,
        } => {
            if protocol_version != PROTOCOL_VERSION {
                return Err(ProtocolError::InvalidVersion(protocol_version));
            }
            if !request_id.is_empty() && !is_valid_request_id(&request_id) {
                return Err(ProtocolError::InvalidField("requestId"));
            }
            Ok(HostMessage::Pong {
                protocol_version,
                request_id,
            })
        }
        BackendEvent::Error {
            protocol_version,
            code,
            message,
        } => {
            if protocol_version != PROTOCOL_VERSION {
                return Err(ProtocolError::InvalidVersion(protocol_version));
            }
            if !is_valid_safe_id(&code) {
                return Err(ProtocolError::InvalidField("code"));
            }
            Ok(HostMessage::Error {
                protocol_version,
                request_id: None,
                code,
                message: message.chars().take(240).collect(),
            })
        }
    }
}
