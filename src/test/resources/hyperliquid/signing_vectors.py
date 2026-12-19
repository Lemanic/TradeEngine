# Generuje signing-vectors.json z oficjalnego SDK (pip install hyperliquid-python-sdk==0.24.1):
#   python signing_vectors.py > signing-vectors.json
# Klucz jest zmyślony — nigdy nie wpisuj tu prawdziwego, także testnetowego.
import json, msgpack, eth_account
from hyperliquid.utils.signing import (action_hash, sign_l1_action, order_request_to_order_wire,
                                       order_wires_to_order_action)
from hyperliquid.utils.types import Cloid
KEY = "0x" + "11" * 32   # zmyślony klucz
w = eth_account.Account.from_key(KEY)
cases = []
def case(name, action, vault, nonce, mainnet):
    cases.append({"name": name, "action": action, "vault": vault, "nonce": nonce, "mainnet": mainnet,
                  "msgpack": msgpack.packb(action).hex(),
                  "hash": action_hash(action, vault, nonce, None).hex(),
                  "sig": sign_l1_action(w, action, vault, nonce, None, mainnet)})
o1 = order_request_to_order_wire({"coin": "ETH", "is_buy": True, "sz": 0.1285, "limit_px": 1000.5,
      "reduce_only": False, "order_type": {"limit": {"tif": "Gtc"}}}, 4)
case("limitBuyGtc", order_wires_to_order_action([o1]), None, 1797714000000, False)
o2 = order_request_to_order_wire({"coin": "BTC", "is_buy": True, "sz": 0.00431, "limit_px": 48615,
      "reduce_only": True, "order_type": {"limit": {"tif": "Ioc"}},
      "cloid": Cloid.from_str("0x00000000000000000000000000000001")}, 3)
o3 = order_request_to_order_wire({"coin": "ETH", "is_buy": False, "sz": 0.1285, "limit_px": 1478.7,
      "reduce_only": True, "order_type": {"limit": {"tif": "Ioc"}}}, 4)
case("closePairIocReduceOnly", order_wires_to_order_action([o2, o3]), None, 1797714000001, True)
case("closePairOnSubaccount", order_wires_to_order_action([o2, o3]), "0x" + "ab" * 20, 1797714000002, True)
case("cancel", {"type": "cancel", "cancels": [{"a": 4, "o": 47280012345}]}, None, 1797714000003, False)
case("cancelSmallOid", {"type": "cancel", "cancels": [{"a": 0, "o": 200}]}, None, 0, True)
print(json.dumps({"key": KEY, "address": w.address, "cases": cases}, indent=1))
