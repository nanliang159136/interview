# -*- coding: utf-8 -*-
"""从 data/questions.json 生成「题库_按岗位拆分.xlsx」，每个岗位一个工作表，方便发给 A。"""
import json
import os

import openpyxl
from openpyxl.styles import Alignment, Font, PatternFill

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
QPATH = os.path.join(ROOT, "data", "questions.json")
OUT = os.path.join(ROOT, "题库_按岗位拆分.xlsx")

# 岗位 → sheet 名，按 A 的岗位顺序排列
SHEETS = [
    ("java-backend", "Java后端"),
    ("web-frontend", "Web前端"),
    ("qa-test", "测试开发"),
    ("data-dev", "数据开发"),
]
HEADERS = ["序号", "题目ID", "岗位", "分类", "标签", "难度", "题目", "答题要点", "追问", "参考答案"]


def numbered(items):
    """把字符串数组渲染成 1. 2. 3. 的多行文本，Excel 单元格内换行。"""
    return "\n".join("%d. %s" % (i, s) for i, s in enumerate(items, 1))


def main():
    with open(QPATH, encoding="utf-8") as f:
        data = json.load(f)
    qs = data["questions"]

    wb = openpyxl.Workbook()
    wb.remove(wb.active)
    head_fill = PatternFill("solid", fgColor="4472C4")
    head_font = Font(color="FFFFFF", bold=True)
    wrap_top = Alignment(wrap_text=True, vertical="top")

    for position, sheet_name in SHEETS:
        rows = [q for q in qs if q["position"] == position]
        ws = wb.create_sheet(sheet_name)
        ws.append(HEADERS)
        for cell in ws[1]:
            cell.fill = head_fill
            cell.font = head_font
            cell.alignment = Alignment(horizontal="center", vertical="center")
        for i, q in enumerate(rows, 1):
            ws.append([
                i, q["id"], q["position"], q["category"], "、".join(q["tags"]),
                q["difficulty"], q["question"], numbered(q["key_points"]),
                numbered(q["follow_ups"]), q["good_answer"],
            ])
        # 逐列设列宽与自动换行
        widths = [6, 14, 14, 14, 26, 6, 40, 44, 36, 60]
        for col_idx, width in enumerate(widths, 1):
            ws.column_dimensions[openpyxl.utils.get_column_letter(col_idx)].width = width
        for row in ws.iter_rows(min_row=2):
            for cell in row:
                cell.alignment = wrap_top
        ws.freeze_panes = "A2"
        print("%s: %d 题" % (sheet_name, len(rows)))

    wb.save(OUT)
    print("saved -> %s" % OUT)


if __name__ == "__main__":
    main()
