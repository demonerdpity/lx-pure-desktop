/**
 * @name CI synthetic source metadata
 * @version 1.0.0
 * @author LX Pure test fixtures
 */
// CI link import checks this text only. No request callbacks, URLs or external access.
lx.send(lx.EVENT_NAMES.inited, {
  sources: {tx: {type: "music", actions: ["musicUrl"], qualitys: ["128k"]}}
})
