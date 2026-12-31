use serde::de::{self, DeserializeSeed, MapAccess, SeqAccess, Visitor};
use std::collections::HashSet;
use std::fmt;
use std::io::{self, Read, Write};

pub const MAX_CONTROL_MSG_BYTES: usize = 64 * 1024;
pub const MAX_DATA_MSG_BYTES: usize = 512 * 1024;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FrameError {
    Io(String),
    TruncatedHeader,
    TruncatedBody,
    EmptyFrame,
    TooLarge { len: usize, max: usize },
    InvalidUtf8,
    InvalidJson(String),
    DuplicateKey(String),
}

impl fmt::Display for FrameError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(msg) => write!(f, "error de E/S en framing: {msg}"),
            Self::TruncatedHeader => write!(f, "cabecera de longitud truncada"),
            Self::TruncatedBody => write!(f, "cuerpo de mensaje truncado"),
            Self::EmptyFrame => write!(f, "mensaje vacío"),
            Self::TooLarge { len, max } => write!(f, "mensaje fuera de límite ({len} > {max})"),
            Self::InvalidUtf8 => write!(f, "UTF-8 inválido"),
            Self::InvalidJson(msg) => write!(f, "JSON inválido: {msg}"),
            Self::DuplicateKey(key) => write!(f, "clave JSON duplicada: {key}"),
        }
    }
}

impl std::error::Error for FrameError {}

impl From<io::Error> for FrameError {
    fn from(err: io::Error) -> Self {
        Self::Io(err.to_string())
    }
}

/// Lee un mensaje con prefijo de 4 bytes u32 little-endian (estándar Native Messaging).
/// Devuelve `Ok(None)` únicamente ante EOF limpio en frontera de mensaje.
pub fn read_frame<R: Read>(reader: &mut R, max_len: usize) -> Result<Option<Vec<u8>>, FrameError> {
    let mut header = [0u8; 4];
    let mut read = 0usize;
    while read < 4 {
        match reader.read(&mut header[read..]) {
            Ok(0) => {
                if read == 0 {
                    return Ok(None);
                }
                return Err(FrameError::TruncatedHeader);
            }
            Ok(n) => read += n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e.into()),
        }
    }
    let len = u32::from_le_bytes(header) as usize;
    if len == 0 {
        return Err(FrameError::EmptyFrame);
    }
    if len > max_len {
        return Err(FrameError::TooLarge { len, max: max_len });
    }
    let mut buf = vec![0u8; len];
    let mut offset = 0usize;
    while offset < len {
        match reader.read(&mut buf[offset..]) {
            Ok(0) => return Err(FrameError::TruncatedBody),
            Ok(n) => offset += n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e.into()),
        }
    }
    Ok(Some(buf))
}

/// Escribe un mensaje con prefijo de 4 bytes u32 little-endian y vacía el buffer.
pub fn write_frame<W: Write>(writer: &mut W, payload: &[u8], max_len: usize) -> Result<(), FrameError> {
    if payload.is_empty() {
        return Err(FrameError::EmptyFrame);
    }
    if payload.len() > max_len {
        return Err(FrameError::TooLarge {
            len: payload.len(),
            max: max_len,
        });
    }
    let len = u32::try_from(payload.len()).map_err(|_| FrameError::TooLarge {
        len: payload.len(),
        max: max_len,
    })?;
    writer.write_all(&len.to_le_bytes())?;
    writer.write_all(payload)?;
    writer.flush()?;
    Ok(())
}

struct StrictJsonSeed;

impl<'de> DeserializeSeed<'de> for StrictJsonSeed {
    type Value = ();

    fn deserialize<D>(self, deserializer: D) -> Result<Self::Value, D::Error>
    where
        D: serde::Deserializer<'de>,
    {
        deserializer.deserialize_any(StrictJsonVisitor)
    }
}

struct StrictJsonVisitor;

impl<'de> Visitor<'de> for StrictJsonVisitor {
    type Value = ();

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("JSON estricto sin claves duplicadas")
    }

    fn visit_bool<E: de::Error>(self, _v: bool) -> Result<(), E> {
        Ok(())
    }
    fn visit_i64<E: de::Error>(self, _v: i64) -> Result<(), E> {
        Ok(())
    }
    fn visit_u64<E: de::Error>(self, _v: u64) -> Result<(), E> {
        Ok(())
    }
    fn visit_f64<E: de::Error>(self, v: f64) -> Result<(), E> {
        if v.is_finite() {
            Ok(())
        } else {
            Err(E::custom("constante numérica no finita"))
        }
    }
    fn visit_str<E: de::Error>(self, _v: &str) -> Result<(), E> {
        Ok(())
    }
    fn visit_unit<E: de::Error>(self) -> Result<(), E> {
        Ok(())
    }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq.next_element_seed(StrictJsonSeed)?.is_some() {}
        Ok(())
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        let mut seen = HashSet::new();
        while let Some(key) = map.next_key::<String>()? {
            if !seen.insert(key.clone()) {
                return Err(de::Error::custom(format!("DUP_KEY:{key}")));
            }
            map.next_value_seed(StrictJsonSeed)?;
        }
        Ok(())
    }
}

/// Valida UTF-8 estricto, ausencia de claves JSON duplicadas, ausencia de NaN/Infinity y sin bytes sobrantes.
pub fn validate_strict_json_bytes(raw: &[u8]) -> Result<&str, FrameError> {
    let text = std::str::from_utf8(raw).map_err(|_| FrameError::InvalidUtf8)?;
    let mut de = serde_json::Deserializer::from_str(text);
    StrictJsonSeed.deserialize(&mut de).map_err(|err| {
        let msg = err.to_string();
        if let Some(rest) = msg.strip_prefix("DUP_KEY:") {
            let key = rest.split(" at line").next().unwrap_or(rest).to_string();
            FrameError::DuplicateKey(key)
        } else {
            FrameError::InvalidJson(msg)
        }
    })?;
    de.end().map_err(|err| FrameError::InvalidJson(err.to_string()))?;
    Ok(text)
}
