"""发布准入：未知词对进入审查队列，阻止样本混淆集直接成为全局报错规则。"""
import json


def admit(candidates, sources, approval_path):
    if not approval_path.exists():
        raise ValueError("缺少词对准入清单，禁止发布")
    approved = json.loads(approval_path.read_text(encoding="utf-8"))
    accepted, deferred = {}, []
    for wrong, right in sorted(candidates.items()):
        if approved.get(wrong) != right:
            deferred.append(dict(wrong=wrong, right=right,
                                 sources=sorted(set(sources.get(wrong, []))),
                                 reason="缺少该词对的发布准入，需验证正反语境"))
        else:
            accepted[wrong] = right
    for wrong, right in accepted.items():
        if accepted.get(right) == wrong:
            raise ValueError(f"双向互改冲突：{wrong} / {right}")
    return accepted, deferred
