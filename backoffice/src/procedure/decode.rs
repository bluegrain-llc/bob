use serde::{
    Deserialize, Deserializer,
    de::{Error, IgnoredAny, MapAccess, SeqAccess, Visitor},
};
use std::{fmt, marker::PhantomData};

pub(super) const MAX_COLLECTION_ITEMS: usize = 128;
pub(super) const MAX_DECODED_STEPS: usize = 48;
pub(super) const MAX_TORQUE_SEQUENCES: usize = 8;
pub(super) const MAX_TIGHTENING_PASSES: usize = 16;

/// Serde's usual struct decoder also accepts tuples. Require a named object
/// and leave field names, defaults, duplicates and errors to the derived schema.
pub(super) struct ObjectOnly<D>(pub D, pub &'static str);

struct NamedObject<V>(V, &'static str);

impl<'de, V: Visitor<'de>> Visitor<'de> for NamedObject<V> {
    type Value = V::Value;

    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "a {} object with named fields", self.1)
    }

    fn visit_map<M: MapAccess<'de>>(self, map: M) -> Result<Self::Value, M::Error> {
        self.0.visit_map(map)
    }
}

impl<'de, D: Deserializer<'de>> Deserializer<'de> for ObjectOnly<D> {
    type Error = D::Error;

    fn deserialize_any<V: Visitor<'de>>(self, visitor: V) -> Result<V::Value, Self::Error> {
        self.0.deserialize_map(NamedObject(visitor, self.1))
    }

    serde::forward_to_deserialize_any! {
        bool i8 i16 i32 i64 u8 u16 u32 u64 f32 f64 char str string bytes byte_buf
        option unit unit_struct newtype_struct seq tuple tuple_struct map struct enum
        identifier ignored_any
    }
}

// Keep one field declaration for each public model and its object decoder.
macro_rules! provider_object {
    (
        $(#[$attrs:meta])*
        pub struct $name:ident $(<$parameter:ident>)? {
            $($(#[$field_attrs:meta])* pub $field:ident: $ty:ty),* $(,)?
        }
    ) => {
        $(#[$attrs])*
        #[derive(Debug, serde::Serialize)]
        pub struct $name $(<$parameter>)? {
            $($(#[$field_attrs])* pub $field: $ty),*
        }

        impl<'de $(, $parameter: serde::Deserialize<'de>)?> serde::Deserialize<'de>
            for $name $(<$parameter>)?
        {
            fn deserialize<D: serde::Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
                type Model $(<$parameter>)? = $name $(<$parameter>)?;

                #[derive(serde::Deserialize)]
                #[serde(remote = "Model", deny_unknown_fields)]
                struct Fields $(<$parameter>)? {
                    $($(#[$field_attrs])* $field: $ty),*
                }

                Fields::deserialize($crate::procedure::decode::ObjectOnly(
                    deserializer,
                    stringify!($name),
                ))
            }
        }
    };
}

pub(super) use provider_object;

struct BoundedList<T, const LIMIT: usize>(Vec<T>);

impl<'de, T: Deserialize<'de>, const LIMIT: usize> Deserialize<'de> for BoundedList<T, LIMIT> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct ListVisitor<T, const LIMIT: usize>(PhantomData<T>);
        impl<'de, T: Deserialize<'de>, const LIMIT: usize> Visitor<'de> for ListVisitor<T, LIMIT> {
            type Value = BoundedList<T, LIMIT>;

            fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                write!(f, "a list of at most {LIMIT} items")
            }

            fn visit_seq<S: SeqAccess<'de>>(self, mut seq: S) -> Result<Self::Value, S::Error> {
                let mut items = Vec::new();
                while items.len() < LIMIT {
                    match seq.next_element()? {
                        Some(item) => items.push(item),
                        None => return Ok(BoundedList(items)),
                    }
                }
                if seq.next_element::<IgnoredAny>()?.is_some() {
                    return Err(S::Error::invalid_length(LIMIT + 1, &self));
                }
                Ok(BoundedList(items))
            }
        }
        deserializer.deserialize_seq(ListVisitor::<T, LIMIT>(PhantomData))
    }
}

pub(super) fn optional_list<'de, D, T>(deserializer: D) -> Result<Option<Vec<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    optional_bounded_list::<_, _, MAX_COLLECTION_ITEMS>(deserializer)
}

pub(super) fn optional_bounded_list<'de, D, T, const LIMIT: usize>(
    deserializer: D,
) -> Result<Option<Vec<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<BoundedList<T, LIMIT>>::deserialize(deserializer).map(|list| list.map(|list| list.0))
}

pub(super) fn null_or_default<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    D: Deserializer<'de>,
    T: Default + Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer).map(Option::unwrap_or_default)
}
